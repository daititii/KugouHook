#pragma once

#include <cstdint>

namespace kugou_seamless {

struct Arm64InlineHook {
    void* target = nullptr;
    void* trampoline = nullptr;
    uint32_t origInsns[4] = {0, 0, 0, 0};
    bool installed = false;
};

/**
 * Installs a 16-byte ARM64 inline hook at [target] redirecting to [replacement].
 * Returns 0 on success, negative error code on failure.
 *   -1: invalid args
 *   -2: prologue contains unsupported PC-relative instruction
 *   -3: mmap trampoline failed
 *   -4: mprotect target failed
 */
int installArm64Hook(void* target, void* replacement, Arm64InlineHook* outHook);

/**
 * Restores original 16 bytes at target and unmaps trampoline.
 */
int uninstallArm64Hook(Arm64InlineHook* hook);

} // namespace kugou_seamless
