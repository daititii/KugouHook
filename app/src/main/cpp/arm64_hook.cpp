#include "arm64_hook.h"

#include <android/log.h>
#include <cstring>
#include <sys/mman.h>
#include <unistd.h>

#define LOG_TAG "KugouSeamless"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace kugou_seamless {

namespace {

constexpr uint32_t kInsnLdrX16Pc8 = 0x58000050u; // LDR X16, #8
constexpr uint32_t kInsnBrX16     = 0xD61F0200u; // BR  X16

bool isPcRelativeInsn(uint32_t insn) {
    // B / BL: op0 = x00101
    if ((insn & 0x7C000000u) == 0x14000000u) return true;
    // B.cond: 01010100 ... 0 ...
    if ((insn & 0xFF000010u) == 0x54000000u) return true;
    // CBZ / CBNZ: x011010x
    if ((insn & 0x7E000000u) == 0x34000000u) return true;
    // TBZ / TBNZ: x011011x
    if ((insn & 0x7E000000u) == 0x36000000u) return true;
    // ADR / ADRP: x xx10000
    if ((insn & 0x1F000000u) == 0x10000000u) return true;
    // LDR (literal): xx011000
    if ((insn & 0x3B000000u) == 0x18000000u) return true;
    return false;
}

void writeJump16(void* dst, uint64_t addr) {
    auto* p = static_cast<uint32_t*>(dst);
    p[0] = kInsnLdrX16Pc8;
    p[1] = kInsnBrX16;
    std::memcpy(&p[2], &addr, sizeof(addr));
}

} // namespace

int installArm64Hook(void* target, void* replacement, Arm64InlineHook* outHook) {
    if (!target || !replacement || !outHook) return -1;
    if (outHook->installed) return 0;

    auto* insns = static_cast<uint32_t*>(target);
    for (int i = 0; i < 4; ++i) {
        if (isPcRelativeInsn(insns[i])) {
            LOGE("arm64_hook: PC-relative insn at +%d: 0x%08x", i * 4, insns[i]);
            return -2;
        }
        outHook->origInsns[i] = insns[i];
    }

    const long pageSize = sysconf(_SC_PAGESIZE);
    if (pageSize <= 0) return -3;

    void* tramp = mmap(
        nullptr,
        static_cast<size_t>(pageSize),
        PROT_READ | PROT_WRITE,
        MAP_PRIVATE | MAP_ANONYMOUS,
        -1,
        0
    );
    if (tramp == MAP_FAILED) {
        LOGE("arm64_hook: mmap trampoline failed");
        return -3;
    }

    // Build trampoline: 4 original prologue instructions + jump back to target + 16.
    auto* t32 = static_cast<uint32_t*>(tramp);
    for (int i = 0; i < 4; ++i) {
        t32[i] = outHook->origInsns[i];
    }
    const uint64_t resumeAddr = reinterpret_cast<uint64_t>(target) + 16u;
    writeJump16(&t32[4], resumeAddr);
    if (mprotect(tramp, static_cast<size_t>(pageSize), PROT_READ | PROT_EXEC) != 0) {
        LOGE("arm64_hook: mprotect RX trampoline failed");
        munmap(tramp, static_cast<size_t>(pageSize));
        return -3;
    }
    __builtin___clear_cache(static_cast<char*>(tramp), static_cast<char*>(tramp) + 32);

    const uintptr_t targetAddr = reinterpret_cast<uintptr_t>(target);
    const uintptr_t startPage = targetAddr & ~(static_cast<uintptr_t>(pageSize) - 1u);
    const uintptr_t endPage = (targetAddr + 15u) & ~(static_cast<uintptr_t>(pageSize) - 1u);
    const size_t protLen = static_cast<size_t>(endPage - startPage + pageSize);

    if (mprotect(reinterpret_cast<void*>(startPage), protLen, PROT_READ | PROT_WRITE | PROT_EXEC) != 0) {
        LOGE("arm64_hook: mprotect RWX failed at %p", target);
        munmap(tramp, static_cast<size_t>(pageSize));
        return -4;
    }

    writeJump16(target, reinterpret_cast<uint64_t>(replacement));
    __builtin___clear_cache(static_cast<char*>(target), static_cast<char*>(target) + 16);

    // Best-effort restore RX
    mprotect(reinterpret_cast<void*>(startPage), protLen, PROT_READ | PROT_EXEC);

    outHook->target = target;
    outHook->trampoline = tramp;
    outHook->installed = true;
    LOGI("arm64_hook: installed at %p -> %p (tramp=%p)", target, replacement, tramp);
    return 0;
}

int uninstallArm64Hook(Arm64InlineHook* hook) {
    if (!hook || !hook->installed || !hook->target) return 0;

    const long pageSize = sysconf(_SC_PAGESIZE);
    if (pageSize > 0) {
        const uintptr_t targetAddr = reinterpret_cast<uintptr_t>(hook->target);
        const uintptr_t startPage = targetAddr & ~(static_cast<uintptr_t>(pageSize) - 1u);
        const uintptr_t endPage = (targetAddr + 15u) & ~(static_cast<uintptr_t>(pageSize) - 1u);
        const size_t protLen = static_cast<size_t>(endPage - startPage + pageSize);

        if (mprotect(reinterpret_cast<void*>(startPage), protLen, PROT_READ | PROT_WRITE | PROT_EXEC) == 0) {
            std::memcpy(hook->target, hook->origInsns, sizeof(hook->origInsns));
            __builtin___clear_cache(
                static_cast<char*>(hook->target),
                static_cast<char*>(hook->target) + 16
            );
            mprotect(reinterpret_cast<void*>(startPage), protLen, PROT_READ | PROT_EXEC);
        }

        // Intentionally leave the 4KB RX trampoline mapped: audio threads calling
        // orig() outside gMutex may still be executing in it during teardown/hot-reload.
        // Keeping it avoids SIGSEGV at the cost of a single page per uninstall.
    }

    hook->target = nullptr;
    hook->trampoline = nullptr;
    hook->installed = false;
    LOGI("arm64_hook: uninstalled");
    return 0;
}

} // namespace kugou_seamless
