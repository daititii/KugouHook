#include "arm64_hook.h"

#include <algorithm>
#include <android/log.h>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <dlfcn.h>
#include <elf.h>
#include <jni.h>
#include <link.h>
#include <mutex>
#include <sstream>
#include <string>
#include <unistd.h>
#include <vector>

#define LOG_TAG "KugouSeamless"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

constexpr const char* kQssSymbol =
    "_ZN11KugouPlayer16CacheAudioOutput33readBufferWithQualitySeamlessPlayEPiPlS2_";
constexpr const char* kSampleRateSymbol =
    "_ZNK11KugouPlayer16CacheAudioOutput17effectSampleRate_Ev";

constexpr int kModePassthrough  = 0;
constexpr int kModeRecording    = 1;
constexpr int kModeArmedCapture = 2;
constexpr int kModeLooping      = 3;

constexpr int kChannels = 2;
constexpr int64_t kMaxRecordSeconds = 600; // 10 min safety cap
constexpr int64_t kMaxRingSeconds   = 300; // 5 min ring safety cap
constexpr int64_t kSeekThresholdUs  = 250000; // 250 ms PTS jump -> seek detected

using QssFn = uint8_t* (*)(void* self, int32_t* outLen, int64_t* outPtsUs, int64_t* outArg3);
using SampleRateFn = int32_t (*)(void* self);

struct LfLoopPoint {
    int64_t loopStart;
    int64_t loopEnd;
    float   noteDiff;
    float   loudnessDiff;
    float   score;
    int32_t pad;
};
static_assert(sizeof(LfLoopPoint) == 32, "lf_loop_point_t must be 32 bytes");

using LfAnalyzePcmFn = int (*)(
    const float* pcm,
    int64_t numFrames,
    int sampleRate,
    int channels,
    int topN,
    LfLoopPoint* out,
    int capacity
);
using LfGetLastErrorFn = const char* (*)();

struct EngineState {
    int mode = kModePassthrough;
    int sampleRate = 44100;
    int bytesPerSample = 4; // 4=float32, 2=int16 (auto-detected per stream)
    bool formatLocked = false;
    int64_t fmtWindowStartPtsUs = 0;
    int64_t fmtWindowBytes = 0;
    bool fmtWindowStarted = false;

    // Recording state
    FILE* recFp = nullptr;
    std::string recPath;
    int64_t recFrames = 0;
    int64_t recStartPtsUs = 0;
    int64_t recExpectedNextPtsUs = 0;
    bool recHasPrevPts = false;
    int64_t recResets = 0;
    bool recWrappedFinalized = false;

    // Armed capture / ring state
    int64_t targetPtsAUs = 0;
    int64_t targetPtsBUs = 0;
    bool ringPreloaded = false;
    bool captureStarted = false;
    void* captureSelf = nullptr;
    int64_t captureExpectedNextPtsUs = 0;
    std::vector<uint8_t> ringBuf;

    // Looping state
    void* loopSelf = nullptr;
    size_t ringCursor = 0;
    int64_t loopBasePtsUs = 0;
    uint64_t loopTotalBytesWritten = 0;
    int64_t loopWraps = 0;
    int64_t maxLoopWraps = 0; // 0 = infinite, N >= 1 = exit to B->Outro after N wraps
};

std::mutex gMutex;
EngineState gState;
std::atomic<int> gFastMode{kModePassthrough};
std::atomic<int64_t> gLastPtsUs{0};
std::atomic<int64_t> gTotalCallbacks{0};
std::atomic<int64_t> gLoopDisplayPosMs{-1};
std::atomic<bool> gCaptureActive{false};
std::atomic<bool> gMissedA{false};
std::atomic<bool> gLoopCompleted{false};

kugou_seamless::Arm64InlineHook gQssHook;
SampleRateFn gSampleRateFn = nullptr;

std::mutex gLfMutex;
void* gLfHandle = nullptr;
LfAnalyzePcmFn gLfAnalyzePcm = nullptr;
LfGetLastErrorFn gLfGetLastError = nullptr;

struct ElfSymSearch {
    const char* libSubstring = nullptr;
    const char* sym1Name = nullptr;
    const char* sym2Name = nullptr;
    void* sym1Addr = nullptr;
    void* sym2Addr = nullptr;
    bool libFound = false;
};

int elfIterateCallback(struct dl_phdr_info* info, size_t, void* data) {
    auto* ctx = static_cast<ElfSymSearch*>(data);
    if (!info || !info->dlpi_name || !std::strstr(info->dlpi_name, ctx->libSubstring)) {
        return 0;
    }
    ctx->libFound = true;
    const uintptr_t base = static_cast<uintptr_t>(info->dlpi_addr);

    const ElfW(Dyn)* dyn = nullptr;
    for (int i = 0; i < info->dlpi_phnum; ++i) {
        if (info->dlpi_phdr[i].p_type == PT_DYNAMIC) {
            dyn = reinterpret_cast<const ElfW(Dyn)*>(base + info->dlpi_phdr[i].p_vaddr);
            break;
        }
    }
    if (!dyn) return 1;

    uintptr_t symtabRaw = 0;
    uintptr_t strtabRaw = 0;
    uintptr_t hashRaw = 0;
    uintptr_t gnuHashRaw = 0;

    for (const ElfW(Dyn)* d = dyn; d->d_tag != DT_NULL; ++d) {
        switch (d->d_tag) {
            case DT_SYMTAB:   symtabRaw = d->d_un.d_ptr; break;
            case DT_STRTAB:   strtabRaw = d->d_un.d_ptr; break;
            case DT_HASH:     hashRaw = d->d_un.d_ptr; break;
            case DT_GNU_HASH: gnuHashRaw = d->d_un.d_ptr; break;
            default: break;
        }
    }
    if (!symtabRaw || !strtabRaw) return 1;

    auto fixVa = [base](uintptr_t p) -> uintptr_t {
        return (p < base) ? (base + p) : p;
    };

    const auto* syms = reinterpret_cast<const ElfW(Sym)*>(fixVa(symtabRaw));
    const char* strs = reinterpret_cast<const char*>(fixVa(strtabRaw));

    uint32_t numSyms = 0;
    if (hashRaw) {
        const auto* hash = reinterpret_cast<const uint32_t*>(fixVa(hashRaw));
        numSyms = hash[1];
    } else if (gnuHashRaw) {
        const auto* gh = reinterpret_cast<const uint32_t*>(fixVa(gnuHashRaw));
        const uint32_t nbuckets = gh[0];
        const uint32_t symoffset = gh[1];
        const uint32_t bloomSize = gh[2];
        const auto* bloom = reinterpret_cast<const uint64_t*>(gh + 4);
        const auto* buckets = reinterpret_cast<const uint32_t*>(bloom + bloomSize);
        const auto* chains = buckets + nbuckets;

        uint32_t maxSym = 0;
        for (uint32_t b = 0; b < nbuckets; ++b) {
            if (buckets[b] > maxSym) maxSym = buckets[b];
        }
        if (maxSym > 0 && maxSym >= symoffset) {
            uint32_t idx = maxSym;
            while ((chains[idx - symoffset] & 1u) == 0u) {
                idx++;
            }
            numSyms = idx + 1;
        }
    }

    for (uint32_t i = 0; i < numSyms; ++i) {
        if (syms[i].st_shndx == SHN_UNDEF || syms[i].st_value == 0) continue;
        const char* name = strs + syms[i].st_name;
        if (!ctx->sym1Addr && ctx->sym1Name && std::strcmp(name, ctx->sym1Name) == 0) {
            ctx->sym1Addr = reinterpret_cast<void*>(base + syms[i].st_value);
        } else if (!ctx->sym2Addr && ctx->sym2Name && std::strcmp(name, ctx->sym2Name) == 0) {
            ctx->sym2Addr = reinterpret_cast<void*>(base + syms[i].st_value);
        }
        if (ctx->sym1Addr && (!ctx->sym2Name || ctx->sym2Addr)) break;
    }
    return 1;
}

int querySampleRate(void* self, int fallback) {
    if (gSampleRateFn && self) {
        int sr = gSampleRateFn(self);
        if (sr >= 8000 && sr <= 192000) {
            return sr;
        }
    }
    return (fallback >= 8000 && fallback <= 192000) ? fallback : 44100;
}

// Inspects PCM bytes to distinguish float32 ([-2.0, 2.0]) from int16 (arbitrary bit patterns).
int detectBytesPerSampleFromBytes(const uint8_t* data, int32_t len) {
    if (!data || len < 64) return 4;
    const int count = (len / 4 < 64) ? (len / 4) : 64;
    int nonZero = 0;
    int invalidFloat = 0;
    for (int i = 0; i < count; ++i) {
        float f = 0.0f;
        std::memcpy(&f, data + i * 4, sizeof(float));
        if (f == 0.0f) continue;
        nonZero++;
        if (!std::isfinite(f) || std::fabs(f) > 2.5f || std::fabs(f) < 1e-12f) {
            invalidFloat++;
        }
    }
    if (nonZero >= 4 && invalidFloat * 2 >= nonZero) {
        return 2; // int16
    }
    return 4; // float32
}

void updateFormatLocked(const uint8_t* rv, int32_t len, int64_t pts, int sr) {
    if (gState.formatLocked) return;

    if (!gState.fmtWindowStarted) {
        // Packet #1 byte heuristic (instant initial estimate)
        int initial = detectBytesPerSampleFromBytes(rv, len);
        if (initial != gState.bytesPerSample) {
            LOGI("initial byte-heuristic bytesPerSample=%d", initial);
            gState.bytesPerSample = initial;
        }
        gState.fmtWindowStartPtsUs = pts;
        gState.fmtWindowBytes = len;
        gState.fmtWindowStarted = true;
        return;
    }

    const int64_t dtUs = pts - gState.fmtWindowStartPtsUs;
    if (dtUs < 0 || dtUs > 3000000) {
        // Seek or wrap during calibration window -> restart window
        gState.fmtWindowStartPtsUs = pts;
        gState.fmtWindowBytes = len;
        return;
    }

    if (dtUs >= 500000) {
        // Accumulate >= 0.5s so MP3/AAC packet-size jitter averages out completely
        const double bpsMeasured =
            (static_cast<double>(gState.fmtWindowBytes) * 1000000.0) /
            (static_cast<double>(dtUs) * static_cast<double>(sr) * static_cast<double>(kChannels));
        int detected = (bpsMeasured < 3.0) ? 2 : 4;
        if (detected != gState.bytesPerSample) {
            if (gState.mode == kModeRecording && gState.recFrames > 0) {
                const int64_t prevBytes = gState.recFrames * kChannels * gState.bytesPerSample;
                gState.recFrames = prevBytes / (kChannels * detected);
            }
            gState.bytesPerSample = detected;
        }
        gState.formatLocked = true;
        LOGI("locked bytesPerSample=%d (measured=%.2f over %lldms, sr=%d)",
             detected, bpsMeasured, static_cast<long long>(dtUs / 1000), sr);
    } else {
        gState.fmtWindowBytes += len;
    }
}

void closeRecFileLocked() {
    if (gState.recFp) {
        std::fflush(gState.recFp);
        std::fclose(gState.recFp);
        gState.recFp = nullptr;
    }
}

// Returns actual bytes written into rv (may be < len on final packet when exiting to B->Outro).
int32_t writeRingPacketLocked(uint8_t* rv, int32_t len, int64_t* outPtsUs) {
    const size_t ringSize = gState.ringBuf.size();
    if (ringSize == 0 || len <= 0) return 0;

    const int bytesPerFrame = kChannels * gState.bytesPerSample;
    const double bytesPerSec = static_cast<double>(gState.sampleRate) * static_cast<double>(bytesPerFrame);
    if (outPtsUs) {
        const int64_t virtualPts = gState.loopBasePtsUs +
            static_cast<int64_t>(
                (static_cast<double>(gState.loopTotalBytesWritten) * 1000000.0) / bytesPerSec
            );
        *outPtsUs = virtualPts;
        gLastPtsUs.store(virtualPts, std::memory_order_relaxed);
    }

    size_t remaining = static_cast<size_t>(len);
    size_t dstOff = 0;
    while (remaining > 0) {
        if (gState.ringCursor >= ringSize) {
            gState.ringCursor = 0;
            gState.loopWraps++;
            if (gState.maxLoopWraps > 0 && gState.loopWraps >= gState.maxLoopWraps) {
                // Finished N full loops right at point B -> seamlessly exit to PASSTHROUGH
                // so the frozen underlying decoder resumes at point B and plays the real Outro!
                gState.mode = kModePassthrough;
                gState.loopSelf = nullptr;
                gFastMode.store(kModePassthrough, std::memory_order_release);
                gLoopDisplayPosMs.store(-1, std::memory_order_release);
                gCaptureActive.store(false, std::memory_order_release);
                gLoopCompleted.store(true, std::memory_order_release);
                LOGI("completed %lld/%lld loops at point B -> seamless outro passthrough",
                     static_cast<long long>(gState.loopWraps),
                     static_cast<long long>(gState.maxLoopWraps));
                break;
            }
        }
        const size_t avail = ringSize - gState.ringCursor;
        const size_t chunk = (remaining < avail) ? remaining : avail;
        std::memcpy(rv + dstOff, gState.ringBuf.data() + gState.ringCursor, chunk);
        gState.ringCursor += chunk;
        dstOff += chunk;
        remaining -= chunk;
        if (gState.ringCursor >= ringSize) {
            gState.ringCursor = 0;
            gState.loopWraps++;
            if (gState.maxLoopWraps > 0 && gState.loopWraps >= gState.maxLoopWraps) {
                gState.mode = kModePassthrough;
                gState.loopSelf = nullptr;
                gFastMode.store(kModePassthrough, std::memory_order_release);
                gLoopDisplayPosMs.store(-1, std::memory_order_release);
                gCaptureActive.store(false, std::memory_order_release);
                gLoopCompleted.store(true, std::memory_order_release);
                LOGI("completed %lld/%lld loops at point B -> seamless outro passthrough",
                     static_cast<long long>(gState.loopWraps),
                     static_cast<long long>(gState.maxLoopWraps));
                break;
            }
        }
    }
    gState.loopTotalBytesWritten += static_cast<uint64_t>(dstOff);
    if (gState.mode == kModeLooping) {
        const int64_t displayUs = gState.loopBasePtsUs +
            static_cast<int64_t>((static_cast<double>(gState.ringCursor) * 1000000.0) / bytesPerSec);
        gLoopDisplayPosMs.store(displayUs / 1000, std::memory_order_release);
    }
    return static_cast<int32_t>(dstOff);
}

uint8_t* hookedQss(void* self, int32_t* outLen, int64_t* outPtsUs, int64_t* outArg3) {
    // Fast path for LOOPING: bypass orig() completely so the underlying file decoder
    // never advances, never hits original-song EOF, never stalls on disk/network/seek,
    // and never returns nullptr/len==0 in the middle of the A->B loop!
    if (gFastMode.load(std::memory_order_acquire) == kModeLooping) {
        std::lock_guard<std::mutex> lock(gMutex);
        if (gState.mode == kModeLooping &&
            !gState.ringBuf.empty() &&
            (gState.loopSelf == nullptr || gState.loopSelf == self) &&
            outLen != nullptr) {
            if (gState.loopSelf == nullptr) {
                gState.loopSelf = self;
            }
            constexpr int32_t kLoopChunkBytes = 8192;
            auto* buf = static_cast<uint8_t*>(::operator new(static_cast<size_t>(kLoopChunkBytes)));
            if (outArg3) *outArg3 = -1;
            const int32_t written = writeRingPacketLocked(buf, kLoopChunkBytes, outPtsUs);
            if (written > 0) {
                *outLen = written;
                gTotalCallbacks.fetch_add(1, std::memory_order_relaxed);
                return buf;
            }
            ::operator delete(buf);
            // Completed right on boundary -> fall through to orig() for seamless B->Outro!
        }
    }

    auto orig = reinterpret_cast<QssFn>(gQssHook.trampoline);
    uint8_t* rv = orig(self, outLen, outPtsUs, outArg3);
    gTotalCallbacks.fetch_add(1, std::memory_order_relaxed);

    if (!rv || !outLen) return rv;
    const int32_t len = *outLen;
    if (len <= 0) return rv;

    const int64_t pts = outPtsUs ? *outPtsUs : 0;
    gLastPtsUs.store(pts, std::memory_order_relaxed);

    // Lock-free fast path when inactive
    if (gFastMode.load(std::memory_order_acquire) == kModePassthrough) {
        return rv;
    }

    std::lock_guard<std::mutex> lock(gMutex);
    const int mode = gState.mode;
    if (mode == kModePassthrough) {
        return rv;
    }

    const int sr = querySampleRate(self, gState.sampleRate);
    gState.sampleRate = sr;
    if (mode != kModeLooping) {
        updateFormatLocked(rv, len, pts, sr);
    }
    const int bytesPerFrame = kChannels * gState.bytesPerSample;
    const double bytesPerSec = static_cast<double>(sr) * static_cast<double>(bytesPerFrame);

    if (mode == kModeRecording) {
        if (!gState.recFp) return rv;

        if (!gState.recHasPrevPts) {
            gState.recStartPtsUs = pts;
            gState.recHasPrevPts = true;
        } else if (std::llabs(pts - gState.recExpectedNextPtsUs) > kSeekThresholdUs) {
            // Because PlayController.setLoop(-1) is active, the native decoder wraps pts -> 0
            // a few ms BEFORE Java onCompletion() fires. If we already recorded >= 10s and pts
            // wrapped back near 0, finalize and freeze the recording instead of wiping it!
            if (gState.recFrames >= static_cast<int64_t>(sr) * 10 &&
                pts < 2000000 &&
                gState.recExpectedNextPtsUs > 10000000) {
                closeRecFileLocked();
                gState.recWrappedFinalized = true;
                gState.mode = kModePassthrough;
                gFastMode.store(kModePassthrough, std::memory_order_release);
                LOGI("recording finalized on EOF wrap (frames=%lld, sr=%d, bps=%d, startPtsUs=%lld)",
                     static_cast<long long>(gState.recFrames),
                     sr,
                     gState.bytesPerSample,
                     static_cast<long long>(gState.recStartPtsUs));
                return rv;
            }

            // Genuine user seek / discontinuity: reset buffer from new position
            std::fseek(gState.recFp, 0, SEEK_SET);
            int fd = fileno(gState.recFp);
            if (fd >= 0) {
                (void)ftruncate(fd, 0);
            }
            gState.recFrames = 0;
            gState.recStartPtsUs = pts;
            gState.recResets++;
            LOGI("recording seek reset #%lld at pts=%lld (expected=%lld)",
                 static_cast<long long>(gState.recResets),
                 static_cast<long long>(pts),
                 static_cast<long long>(gState.recExpectedNextPtsUs));
        }

        const int64_t maxFrames = static_cast<int64_t>(sr) * kMaxRecordSeconds;
        if (gState.recFrames < maxFrames) {
            const size_t written = std::fwrite(rv, 1, static_cast<size_t>(len), gState.recFp);
            if (written == static_cast<size_t>(len)) {
                gState.recFrames += static_cast<int64_t>(len / bytesPerFrame);
            }
        }
        gState.recExpectedNextPtsUs = pts +
            static_cast<int64_t>((static_cast<double>(len) * 1000000.0) / bytesPerSec);
        return rv;
    }

    if (mode == kModeArmedCapture) {
        const size_t maxRingBytes = static_cast<size_t>(sr) * bytesPerFrame * kMaxRingSeconds;
        const size_t minRingBytes = static_cast<size_t>(sr) * bytesPerFrame / 2; // 0.5s

        // If another CacheAudioOutput instance (e.g. pre-cache / old player) calls qss, ignore it
        if (gState.captureStarted && gState.captureSelf && self != gState.captureSelf) {
            return rv;
        }

        if (!gState.ringPreloaded) {
            if (pts >= gState.targetPtsAUs && pts < gState.targetPtsBUs) {
                if (!gState.captureStarted) {
                    // Only start capturing when entering near ptsA (within +500ms)
                    if (pts <= gState.targetPtsAUs + 500000) {
                        gState.captureStarted = true;
                        gState.captureSelf = self;
                        gState.captureExpectedNextPtsUs = pts;
                        gState.ringBuf.clear();
                        gCaptureActive.store(true, std::memory_order_release);
                        gMissedA.store(false, std::memory_order_release);
                        LOGI("capture started at pts=%lld (targetA=%lld self=%p)",
                             static_cast<long long>(pts),
                             static_cast<long long>(gState.targetPtsAUs),
                             self);
                    } else {
                        gMissedA.store(true, std::memory_order_release);
                        return rv;
                    }
                } else {
                    // Only reset on real seek: backward > 200ms or forward jump > 2s
                    const int64_t delta = pts - gState.captureExpectedNextPtsUs;
                    if (delta < -200000 || delta > 2000000) {
                        LOGI("capture seek reset at pts=%lld (prev=%lld, bytes=%zu)",
                             static_cast<long long>(pts),
                             static_cast<long long>(gState.captureExpectedNextPtsUs),
                             gState.ringBuf.size());
                        gState.ringBuf.clear();
                        if (pts <= gState.targetPtsAUs + 500000) {
                            gState.captureStarted = true;
                            gState.captureSelf = self;
                            gState.captureExpectedNextPtsUs = pts;
                            gCaptureActive.store(true, std::memory_order_release);
                            gMissedA.store(false, std::memory_order_release);
                        } else {
                            gState.captureStarted = false;
                            gState.captureSelf = nullptr;
                            gCaptureActive.store(false, std::memory_order_release);
                            gMissedA.store(true, std::memory_order_release);
                            return rv;
                        }
                    }
                }

                if (gState.ringBuf.size() + static_cast<size_t>(len) <= maxRingBytes) {
                    const size_t oldSize = gState.ringBuf.size();
                    gState.ringBuf.resize(oldSize + static_cast<size_t>(len));
                    std::memcpy(gState.ringBuf.data() + oldSize, rv, static_cast<size_t>(len));
                }
                gState.captureExpectedNextPtsUs = pts;
                return rv;
            } else if (pts >= gState.targetPtsBUs && !gState.captureStarted) {
                gMissedA.store(true, std::memory_order_release);
                return rv;
            } else if (pts < gState.targetPtsAUs && gState.captureStarted) {
                LOGI("capture reset (pts=%lld < targetA=%lld)",
                     static_cast<long long>(pts),
                     static_cast<long long>(gState.targetPtsAUs));
                gState.ringBuf.clear();
                gState.captureStarted = false;
                gState.captureSelf = nullptr;
                gCaptureActive.store(false, std::memory_order_release);
                gMissedA.store(false, std::memory_order_release);
                return rv;
            }
        } else {
            // Ring is already preloaded: mark captureActive as soon as pts enters [A, B)
            gCaptureActive.store(pts >= gState.targetPtsAUs, std::memory_order_release);
            gMissedA.store(false, std::memory_order_release);
        }

        // Trigger LOOPING when pts crosses targetPtsBUs (within +2s window)
        if (pts >= gState.targetPtsBUs &&
            pts <= gState.targetPtsBUs + 2000000 &&
            gState.ringBuf.size() >= minRingBytes) {
            gState.mode = kModeLooping;
            gState.loopSelf = self;
            gState.ringCursor = 0;
            gState.loopBasePtsUs = gState.targetPtsAUs;
            gState.loopTotalBytesWritten = 0;
            gState.loopWraps = 0;
            gFastMode.store(kModeLooping, std::memory_order_release);
            LOGI("entered LOOPING at pts=%lld (targetB=%lld, ringBytes=%zu, sr=%d, bps=%d, self=%p)",
                 static_cast<long long>(pts),
                 static_cast<long long>(gState.targetPtsBUs),
                 gState.ringBuf.size(),
                 sr,
                 gState.bytesPerSample,
                 self);
            const int32_t written = writeRingPacketLocked(rv, len, outPtsUs);
            if (written > 0) {
                *outLen = written;
            }
            gLoopCompleted.store(false, std::memory_order_release);
        }
        return rv;
    }

    if (mode == kModeLooping) {
        writeRingPacketLocked(rv, len, outPtsUs);
        return rv;
    }

    return rv;
}

std::string escapeJsonString(const char* s) {
    std::string out;
    if (!s) return out;
    for (const unsigned char* p = reinterpret_cast<const unsigned char*>(s); *p; ++p) {
        const unsigned char c = *p;
        switch (c) {
            case '\\': out += "\\\\"; break;
            case '"':  out += "\\\""; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (c < 0x20) {
                    char buf[7];
                    std::snprintf(buf, sizeof(buf), "\\u%04x", c);
                    out += buf;
                } else {
                    out += static_cast<char>(c);
                }
                break;
        }
    }
    return out;
}

float finiteOrZero(float v) {
    return std::isfinite(v) ? v : 0.0f;
}

bool ensureLoopfinderLoaded(
    const char* soPath,
    LfAnalyzePcmFn* outAnalyze,
    LfGetLastErrorFn* outErrFn,
    std::string* errOut
) {
    std::lock_guard<std::mutex> lock(gLfMutex);
    if (gLfAnalyzePcm) {
        if (outAnalyze) *outAnalyze = gLfAnalyzePcm;
        if (outErrFn) *outErrFn = gLfGetLastError;
        return true;
    }
    if (!soPath || soPath[0] == '\0') {
        if (errOut) *errOut = "empty loopfinder path";
        return false;
    }
    void* h = dlopen(soPath, RTLD_NOW | RTLD_LOCAL);
    if (!h) {
        if (errOut) {
            const char* e = dlerror();
            *errOut = std::string("dlopen failed: ") + (e ? e : "unknown");
        }
        return false;
    }
    auto fn = reinterpret_cast<LfAnalyzePcmFn>(dlsym(h, "lf_analyze_pcm"));
    if (!fn) {
        if (errOut) *errOut = "dlsym lf_analyze_pcm failed";
        return false;
    }
    auto errFn = reinterpret_cast<LfGetLastErrorFn>(dlsym(h, "lf_get_last_error"));
    gLfHandle = h;
    gLfAnalyzePcm = fn;
    gLfGetLastError = errFn;
    if (outAnalyze) *outAnalyze = fn;
    if (outErrFn) *outErrFn = errFn;
    LOGI("loaded libloopfinder.so from %s", soPath);
    return true;
}

} // namespace

extern "C" {

JNIEXPORT jint JNICALL
Java_dev_kugou_kugouhook_seamless_SeamlessNativeBridge_nativeInstallHook(JNIEnv*, jclass) {
    std::lock_guard<std::mutex> lock(gMutex);
    if (gQssHook.installed) return 1;

    void* sym = nullptr;
    void* srSym = nullptr;

    ElfSymSearch search;
    search.libSubstring = "libkugouplayer.so";
    search.sym1Name = kQssSymbol;
    search.sym2Name = kSampleRateSymbol;
    dl_iterate_phdr(elfIterateCallback, &search);

    if (search.libFound) {
        sym = search.sym1Addr;
        srSym = search.sym2Addr;
        LOGI("dl_iterate_phdr found libkugouplayer.so: qss=%p sr=%p", sym, srSym);
    } else {
        sym = dlsym(RTLD_DEFAULT, kQssSymbol);
        srSym = dlsym(RTLD_DEFAULT, kSampleRateSymbol);
    }

    if (!search.libFound && !sym) {
        return -10; // libkugouplayer.so not loaded yet
    }
    if (!sym) {
        LOGE("symbol not found: %s", kQssSymbol);
        return -11;
    }

    if (srSym) {
        gSampleRateFn = reinterpret_cast<SampleRateFn>(srSym);
        LOGI("resolved effectSampleRate_ at %p", srSym);
    }

    int rc = kugou_seamless::installArm64Hook(sym, reinterpret_cast<void*>(&hookedQss), &gQssHook);
    if (rc != 0) {
        LOGE("installArm64Hook failed: %d", rc);
        return rc;
    }
    return 0;
}

JNIEXPORT jint JNICALL
Java_dev_kugou_kugouhook_seamless_SeamlessNativeBridge_nativeUninstallHook(JNIEnv*, jclass) {
    std::lock_guard<std::mutex> lock(gMutex);
    closeRecFileLocked();
    gState.mode = kModePassthrough;
    gState.ringBuf.clear();
    gState.ringBuf.shrink_to_fit();
    gFastMode.store(kModePassthrough, std::memory_order_release);
    gLoopDisplayPosMs.store(-1, std::memory_order_release);
    gCaptureActive.store(false, std::memory_order_release);
    gMissedA.store(false, std::memory_order_release);
    gLoopCompleted.store(false, std::memory_order_release);
    return kugou_seamless::uninstallArm64Hook(&gQssHook);
}

JNIEXPORT void JNICALL
Java_dev_kugou_kugouhook_seamless_SeamlessNativeBridge_nativeSetPassthrough(JNIEnv*, jclass) {
    std::lock_guard<std::mutex> lock(gMutex);
    closeRecFileLocked();
    gState.mode = kModePassthrough;
    gState.ringPreloaded = false;
    gState.loopSelf = nullptr;
    gState.ringBuf.clear();
    gState.ringBuf.shrink_to_fit();
    gState.ringCursor = 0;
    gState.loopTotalBytesWritten = 0;
    gState.loopWraps = 0;
    gFastMode.store(kModePassthrough, std::memory_order_release);
    gLoopDisplayPosMs.store(-1, std::memory_order_release);
    gCaptureActive.store(false, std::memory_order_release);
    gMissedA.store(false, std::memory_order_release);
    gLoopCompleted.store(false, std::memory_order_release);
}

JNIEXPORT jboolean JNICALL
Java_dev_kugou_kugouhook_seamless_SeamlessNativeBridge_nativeStartRecording(
    JNIEnv* env, jclass, jstring jFilePath
) {
    if (!jFilePath) return JNI_FALSE;
    const char* path = env->GetStringUTFChars(jFilePath, nullptr);
    if (!path) return JNI_FALSE;

    std::lock_guard<std::mutex> lock(gMutex);
    closeRecFileLocked();
    gState.ringBuf.clear();
    gState.ringBuf.shrink_to_fit();
    gState.ringPreloaded = false;

    FILE* fp = std::fopen(path, "wb");
    if (!fp) {
        LOGE("fopen for recording failed: %s", path);
        env->ReleaseStringUTFChars(jFilePath, path);
        return JNI_FALSE;
    }

    gState.recFp = fp;
    gState.recPath = path;
    gState.recFrames = 0;
    gState.recStartPtsUs = 0;
    gState.recExpectedNextPtsUs = 0;
    gState.recHasPrevPts = false;
    gState.recResets = 0;
    gState.recWrappedFinalized = false;
    gState.formatLocked = false;
    gState.fmtWindowStarted = false;
    gState.fmtWindowBytes = 0;
    gState.mode = kModeRecording;
    gFastMode.store(kModeRecording, std::memory_order_release);
    gLoopDisplayPosMs.store(-1, std::memory_order_release);
    gCaptureActive.store(false, std::memory_order_release);
    gMissedA.store(false, std::memory_order_release);
    gLoopCompleted.store(false, std::memory_order_release);

    LOGI("started recording to %s", path);
    env->ReleaseStringUTFChars(jFilePath, path);
    return JNI_TRUE;
}

JNIEXPORT jlongArray JNICALL
Java_dev_kugou_kugouhook_seamless_SeamlessNativeBridge_nativeStopRecording(JNIEnv* env, jclass) {
    jlong arr[5] = {0, 44100, 0, 0, 4};
    {
        std::lock_guard<std::mutex> lock(gMutex);
        closeRecFileLocked();
        arr[0] = gState.recFrames;
        arr[1] = gState.sampleRate;
        arr[2] = gState.recStartPtsUs;
        arr[3] = gState.recResets;
        arr[4] = gState.bytesPerSample;
        if (gState.mode == kModeRecording) {
            gState.mode = kModePassthrough;
            gFastMode.store(kModePassthrough, std::memory_order_release);
        }
    }
    jlongArray out = env->NewLongArray(5);
    if (out) env->SetLongArrayRegion(out, 0, 5, arr);
    return out;
}

JNIEXPORT void JNICALL
Java_dev_kugou_kugouhook_seamless_SeamlessNativeBridge_nativeSetMaxLoopWraps(JNIEnv*, jclass, jint maxWraps) {
    std::lock_guard<std::mutex> lock(gMutex);
    gState.maxLoopWraps = (maxWraps > 0) ? maxWraps : 0;
    LOGI("set maxLoopWraps=%lld", static_cast<long long>(gState.maxLoopWraps));
}

JNIEXPORT void JNICALL
Java_dev_kugou_kugouhook_seamless_SeamlessNativeBridge_nativeRearmKeepingRing(JNIEnv*, jclass) {
    std::lock_guard<std::mutex> lock(gMutex);
    if (gState.ringBuf.empty()) return;
    gState.ringPreloaded = true;
    gState.loopSelf = nullptr;
    gState.ringCursor = 0;
    gState.loopTotalBytesWritten = 0;
    gState.loopWraps = 0;
    gState.mode = kModeArmedCapture;
    gFastMode.store(kModeArmedCapture, std::memory_order_release);
    gLoopDisplayPosMs.store(-1, std::memory_order_release);
    gCaptureActive.store(false, std::memory_order_release);
    gMissedA.store(false, std::memory_order_release);
    gLoopCompleted.store(false, std::memory_order_release);
    LOGI("rearmed keeping preloaded ring (bytes=%zu, targetB=%lld)",
         gState.ringBuf.size(), static_cast<long long>(gState.targetPtsBUs));
}

JNIEXPORT void JNICALL
Java_dev_kugou_kugouhook_seamless_SeamlessNativeBridge_nativeArmCapture(
    JNIEnv*, jclass, jlong ptsAUs, jlong ptsBUs, jint sampleRate
) {
    std::lock_guard<std::mutex> lock(gMutex);
    closeRecFileLocked();
    if (sampleRate >= 8000 && sampleRate <= 192000) {
        gState.sampleRate = sampleRate;
    }
    gState.targetPtsAUs = ptsAUs;
    gState.targetPtsBUs = ptsBUs;
    gState.ringPreloaded = false;
    gState.captureStarted = false;
    gState.captureSelf = nullptr;
    gState.loopSelf = nullptr;
    gState.captureExpectedNextPtsUs = 0;
    gState.ringBuf.clear();
    gState.ringCursor = 0;
    gState.loopTotalBytesWritten = 0;
    gState.loopWraps = 0;
    gState.formatLocked = false;
    gState.fmtWindowStarted = false;
    gState.fmtWindowBytes = 0;
    gState.mode = kModeArmedCapture;
    gFastMode.store(kModeArmedCapture, std::memory_order_release);
    gLoopDisplayPosMs.store(-1, std::memory_order_release);
    gCaptureActive.store(false, std::memory_order_release);
    gMissedA.store(false, std::memory_order_release);
    gLoopCompleted.store(false, std::memory_order_release);
    LOGI("armed capture: ptsA=%lld ptsB=%lld sr=%d",
         static_cast<long long>(ptsAUs),
         static_cast<long long>(ptsBUs),
         gState.sampleRate);
}

JNIEXPORT jboolean JNICALL
Java_dev_kugou_kugouhook_seamless_SeamlessNativeBridge_nativeLoadRingFromFile(
    JNIEnv* env,
    jclass,
    jstring jFilePath,
    jlong startFrame,
    jlong endFrame,
    jlong ptsAUs,
    jlong ptsBUs,
    jint sampleRate,
    jint bytesPerSample,
    jboolean immediateLoop
) {
    if (!jFilePath || endFrame <= startFrame) return JNI_FALSE;
    const char* path = env->GetStringUTFChars(jFilePath, nullptr);
    if (!path) return JNI_FALSE;

    const int sr = (sampleRate >= 8000 && sampleRate <= 192000) ? sampleRate : 44100;
    const int bps = (bytesPerSample == 2) ? 2 : 4;
    const int bytesPerFrame = kChannels * bps;
    const int64_t frameCount = endFrame - startFrame;
    const size_t maxBytes = static_cast<size_t>(sr) * bytesPerFrame * kMaxRingSeconds;
    const size_t reqBytes = static_cast<size_t>(frameCount) * bytesPerFrame;
    if (reqBytes == 0 || reqBytes > maxBytes) {
        env->ReleaseStringUTFChars(jFilePath, path);
        return JNI_FALSE;
    }

    FILE* fp = std::fopen(path, "rb");
    env->ReleaseStringUTFChars(jFilePath, path);
    if (!fp) return JNI_FALSE;

    std::vector<uint8_t> buf(reqBytes);
    if (fseeko(fp, static_cast<off_t>(startFrame) * bytesPerFrame, SEEK_SET) != 0) {
        std::fclose(fp);
        return JNI_FALSE;
    }
    const size_t got = std::fread(buf.data(), 1, reqBytes, fp);
    std::fclose(fp);
    const size_t alignedGot = got - (got % static_cast<size_t>(bytesPerFrame));
    if (alignedGot < static_cast<size_t>(sr) * bytesPerFrame / 2) {
        return JNI_FALSE;
    }
    buf.resize(alignedGot);

    std::lock_guard<std::mutex> lock(gMutex);
    closeRecFileLocked();
    gState.sampleRate = sr;
    gState.bytesPerSample = bps;
    gState.targetPtsAUs = ptsAUs;
    gState.targetPtsBUs = ptsBUs;
    gState.ringBuf = std::move(buf);
    gState.ringPreloaded = true;
    gState.loopSelf = nullptr;
    gState.ringCursor = 0;
    gState.loopBasePtsUs = ptsAUs;
    gState.loopTotalBytesWritten = 0;
    gState.loopWraps = 0;

    if (immediateLoop) {
        gState.mode = kModeLooping;
        gFastMode.store(kModeLooping, std::memory_order_release);
        gLoopDisplayPosMs.store(ptsAUs / 1000, std::memory_order_release);
        gCaptureActive.store(true, std::memory_order_release);
        gMissedA.store(false, std::memory_order_release);
        gLoopCompleted.store(false, std::memory_order_release);
        LOGI("loaded ring directly -> LOOPING (bytes=%zu, ptsA=%lld)",
             gState.ringBuf.size(), static_cast<long long>(ptsAUs));
    } else {
        gState.mode = kModeArmedCapture;
        gFastMode.store(kModeArmedCapture, std::memory_order_release);
        gLoopDisplayPosMs.store(-1, std::memory_order_release);
        gCaptureActive.store(false, std::memory_order_release);
        gMissedA.store(false, std::memory_order_release);
        gLoopCompleted.store(false, std::memory_order_release);
        LOGI("preloaded ring -> ARMED (bytes=%zu, targetB=%lld)",
             gState.ringBuf.size(), static_cast<long long>(ptsBUs));
    }
    return JNI_TRUE;
}

JNIEXPORT jlong JNICALL
Java_dev_kugou_kugouhook_seamless_SeamlessNativeBridge_nativeGetLoopDisplayPosMs(JNIEnv*, jclass) {
    return gLoopDisplayPosMs.load(std::memory_order_acquire);
}

JNIEXPORT jlongArray JNICALL
Java_dev_kugou_kugouhook_seamless_SeamlessNativeBridge_nativeGetStats(JNIEnv* env, jclass) {
    jlong arr[12] = {0};
    {
        std::lock_guard<std::mutex> lock(gMutex);
        arr[0] = gState.mode;
        arr[1] = gState.sampleRate;
        arr[2] = gState.recFrames;
        arr[3] = gState.recStartPtsUs;
        arr[4] = gState.recResets;
        arr[5] = static_cast<jlong>(gState.ringBuf.size());
        arr[6] = gState.loopWraps;
        arr[7] = gLastPtsUs.load(std::memory_order_relaxed);
        arr[8] = gTotalCallbacks.load(std::memory_order_relaxed);
        arr[9] = gCaptureActive.load(std::memory_order_acquire) ? 1 : 0;
        arr[10] = gMissedA.load(std::memory_order_acquire) ? 1 : 0;
        arr[11] = gLoopCompleted.load(std::memory_order_acquire) ? 1 : 0;
    }
    jlongArray out = env->NewLongArray(12);
    if (out) env->SetLongArrayRegion(out, 0, 12, arr);
    return out;
}

JNIEXPORT jstring JNICALL
Java_dev_kugou_kugouhook_seamless_SeamlessNativeBridge_nativeAnalyzeFile(
    JNIEnv* env,
    jclass,
    jstring jLoopfinderPath,
    jstring jPcmPath,
    jint sampleRate,
    jint bytesPerSample,
    jint topN
) {
    if (!jLoopfinderPath || !jPcmPath) {
        return env->NewStringUTF("{\"error\":\"null path\"}");
    }
    const char* lfPath = env->GetStringUTFChars(jLoopfinderPath, nullptr);
    const char* pcmPath = env->GetStringUTFChars(jPcmPath, nullptr);

    LfAnalyzePcmFn analyzeFn = nullptr;
    LfGetLastErrorFn getLastErrFn = nullptr;
    std::string err;
    if (!ensureLoopfinderLoaded(lfPath, &analyzeFn, &getLastErrFn, &err)) {
        env->ReleaseStringUTFChars(jLoopfinderPath, lfPath);
        env->ReleaseStringUTFChars(jPcmPath, pcmPath);
        std::string json = "{\"error\":\"" + escapeJsonString(err.c_str()) + "\"}";
        return env->NewStringUTF(json.c_str());
    }
    env->ReleaseStringUTFChars(jLoopfinderPath, lfPath);

    FILE* fp = std::fopen(pcmPath, "rb");
    env->ReleaseStringUTFChars(jPcmPath, pcmPath);
    if (!fp) {
        return env->NewStringUTF("{\"error\":\"cannot open pcm file\"}");
    }

    fseeko(fp, 0, SEEK_END);
    const off_t fileSize = ftello(fp);
    fseeko(fp, 0, SEEK_SET);
    if (fileSize <= 0) {
        std::fclose(fp);
        return env->NewStringUTF("{\"error\":\"empty pcm file\"}");
    }

    const int sr = (sampleRate >= 8000 && sampleRate <= 192000) ? sampleRate : 44100;
    const int bps = (bytesPerSample == 2) ? 2 : 4;
    const int bytesPerFrame = kChannels * bps;
    const int64_t fileFrames = static_cast<int64_t>(fileSize) / bytesPerFrame;
    const int64_t numFrames = std::min<int64_t>(fileFrames, static_cast<int64_t>(sr) * kMaxRecordSeconds);
    if (numFrames < sr * 3) {
        std::fclose(fp);
        return env->NewStringUTF("{\"error\":\"audio too short (<3s)\"}");
    }

    const size_t totalSamples = static_cast<size_t>(numFrames) * kChannels;
    std::vector<float> pcm(totalSamples);
    size_t readSamples = 0;
    if (bps == 2) {
        constexpr size_t kChunkSamples = 65536;
        std::vector<int16_t> chunk(kChunkSamples);
        while (readSamples < totalSamples) {
            const size_t want = std::min(kChunkSamples, totalSamples - readSamples);
            const size_t got = std::fread(chunk.data(), sizeof(int16_t), want, fp);
            if (got == 0) break;
            for (size_t i = 0; i < got; ++i) {
                pcm[readSamples + i] = static_cast<float>(chunk[i]) / 32768.0f;
            }
            readSamples += got;
        }
    } else {
        readSamples = std::fread(pcm.data(), sizeof(float), totalSamples, fp);
    }
    std::fclose(fp);

    const int64_t actualFrames = static_cast<int64_t>(readSamples / kChannels);
    const int cap = (topN > 0 && topN <= 16) ? topN : 5;
    std::vector<LfLoopPoint> pts(static_cast<size_t>(cap));

    const int count = analyzeFn(pcm.data(), actualFrames, sr, kChannels, cap, pts.data(), cap);
    if (count < 0) {
        const char* lfErr = getLastErrFn ? getLastErrFn() : "lf_analyze_pcm failed";
        std::string json = "{\"error\":\"" + escapeJsonString(lfErr ? lfErr : "unknown") + "\"}";
        return env->NewStringUTF(json.c_str());
    }

    std::ostringstream oss;
    oss << "{\"frames\":" << actualFrames << ",\"sampleRate\":" << sr << ",\"points\":[";
    for (int i = 0; i < count; ++i) {
        if (i > 0) oss << ",";
        oss << "{\"startFrame\":" << pts[i].loopStart
            << ",\"endFrame\":" << pts[i].loopEnd
            << ",\"noteDiff\":" << finiteOrZero(pts[i].noteDiff)
            << ",\"loudnessDiff\":" << finiteOrZero(pts[i].loudnessDiff)
            << ",\"score\":" << finiteOrZero(pts[i].score)
            << "}";
    }
    oss << "]}";
    return env->NewStringUTF(oss.str().c_str());
}

} // extern "C"
