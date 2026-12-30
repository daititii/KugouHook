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
constexpr int64_t kMaxRingSeconds   = 600; // 10 min ring cap (aligned with kMaxRecordSeconds)
constexpr int64_t kSeekThresholdUs  = 250000; // 250 ms PTS jump -> seek detected
constexpr int32_t kCrossfadeMs      = 15; // 15 ms cosine pre-roll crossfade at B->A seam
constexpr float   kPiF              = 3.14159265358979323846f;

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
    int64_t targetLoopFrames = 0; // exact (endFrame - startFrame) from loopfinder
    bool ringPreloaded = false;
    bool captureStarted = false;
    void* captureSelf = nullptr;
    int64_t captureExpectedNextPtsUs = 0;
    int64_t preRollExpectedNextPtsUs = 0;
    bool preRollHasPrevPts = false;
    std::vector<uint8_t> preRollBuf; // rolling 15ms audio right before point A
    std::vector<uint8_t> ringBuf;
    std::vector<uint8_t> rawTailBuf;   // unbaked original [B - 15ms, B) for bit-exact final loop -> Outro
    std::vector<uint8_t> outroHeadBuf; // original [B, B + rem) from straddling B packet on entry

    // Looping state
    void* loopSelf = nullptr;
    size_t ringCursor = 0;
    size_t outroHeadCursor = 0;
    bool drainingOutroHead = false;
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
            } else if (gState.mode == kModeArmedCapture && !gState.ringPreloaded) {
                gState.preRollBuf.clear();
                gState.preRollHasPrevPts = false;
                gState.ringBuf.clear();
                gState.captureStarted = false;
                gState.captureSelf = nullptr;
                gState.captureExpectedNextPtsUs = 0;
                gCaptureActive.store(false, std::memory_order_release);
                gMissedA.store(pts > gState.targetPtsAUs + 500000, std::memory_order_release);
                LOGI("format corrected during ARMED_CAPTURE -> cleared preRoll/ring & reset capture");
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

void appendPreRoll(std::vector<uint8_t>& preRoll, const uint8_t* data, size_t len, size_t maxBytes) {
    if (!data || len == 0 || maxBytes == 0) return;
    if (len >= maxBytes) {
        preRoll.assign(data + (len - maxBytes), data + len);
        return;
    }
    const size_t total = preRoll.size() + len;
    if (total > maxBytes) {
        const size_t drop = total - maxBytes;
        preRoll.erase(preRoll.begin(), preRoll.begin() + static_cast<std::ptrdiff_t>(drop));
    }
    const size_t oldSize = preRoll.size();
    preRoll.resize(oldSize + len);
    std::memcpy(preRoll.data() + oldSize, data, len);
}

void crossfadeFrames(
    uint8_t* dstBytes,
    const uint8_t* srcBytes,
    size_t xfFrames,
    int bytesPerSample
) {
    if (!dstBytes || !srcBytes || xfFrames < 2) return;
    if (bytesPerSample == 4) {
        auto* dst = reinterpret_cast<float*>(dstBytes);
        const auto* src = reinterpret_cast<const float*>(srcBytes);
        for (size_t f = 0; f < xfFrames; ++f) {
            const float w = 0.5f * (1.0f - std::cos(kPiF * (static_cast<float>(f) + 0.5f) / static_cast<float>(xfFrames)));
            const float inv = 1.0f - w;
            for (int c = 0; c < kChannels; ++c) {
                const size_t idx = f * kChannels + static_cast<size_t>(c);
                dst[idx] = inv * dst[idx] + w * src[idx];
            }
        }
    } else {
        auto* dst = reinterpret_cast<int16_t*>(dstBytes);
        const auto* src = reinterpret_cast<const int16_t*>(srcBytes);
        for (size_t f = 0; f < xfFrames; ++f) {
            const float w = 0.5f * (1.0f - std::cos(kPiF * (static_cast<float>(f) + 0.5f) / static_cast<float>(xfFrames)));
            const float inv = 1.0f - w;
            for (int c = 0; c < kChannels; ++c) {
                const size_t idx = f * kChannels + static_cast<size_t>(c);
                const float mixed = inv * static_cast<float>(dst[idx]) + w * static_cast<float>(src[idx]);
                const long rounded = std::lround(mixed);
                dst[idx] = static_cast<int16_t>(std::clamp<long>(rounded, -32768L, 32767L));
            }
        }
    }
}

/**
 * Bakes a smooth cosine (Hann) crossfade of [preRoll] (audio immediately preceding point A)
 * into the tail of [ringBuf] (audio immediately preceding point B).
 *
 * At the start of the fade (B - xfMs): weight -> 0 (matches ringBuf seamlessly).
 * At the end of the fade (B - 1 sample): weight -> 1 (equals preRoll[last], which is the
 * exact sample preceding ringBuf[0] = A[0] in the original waveform -> zero discontinuity!).
 * Total ring length (B - A) is preserved to the exact sample.
 */
void bakeTailCrossfade(
    std::vector<uint8_t>& ringBuf,
    const std::vector<uint8_t>& preRoll,
    int bytesPerSample,
    std::vector<uint8_t>* outRawTail = nullptr
) {
    if (outRawTail) outRawTail->clear();
    const int bytesPerFrame = kChannels * bytesPerSample;
    if (bytesPerFrame <= 0 || ringBuf.size() < static_cast<size_t>(bytesPerFrame) * 8) return;

    const size_t ringFrames = ringBuf.size() / static_cast<size_t>(bytesPerFrame);
    const size_t preFrames = preRoll.size() / static_cast<size_t>(bytesPerFrame);
    const size_t xfFrames = std::min(preFrames, ringFrames / 4);
    if (xfFrames < 4) return;

    const size_t xfBytes = xfFrames * static_cast<size_t>(bytesPerFrame);
    uint8_t* tailPtr = ringBuf.data() + (ringBuf.size() - xfBytes);
    const uint8_t* prePtr = preRoll.data() + (preRoll.size() - xfBytes);

    if (outRawTail) {
        outRawTail->assign(tailPtr, tailPtr + xfBytes);
    }
    crossfadeFrames(tailPtr, prePtr, xfFrames, bytesPerSample);
    LOGI("baked %zu-frame cosine pre-roll crossfade into ring tail (bps=%d)", xfFrames, bytesPerSample);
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

    auto finishLoopToPassthrough = [&]() {
        gState.mode = kModePassthrough;
        gState.loopSelf = nullptr;
        gState.drainingOutroHead = false;
        gState.outroHeadCursor = 0;
        gFastMode.store(kModePassthrough, std::memory_order_release);
        gLoopDisplayPosMs.store(-1, std::memory_order_release);
        gCaptureActive.store(false, std::memory_order_release);
        gLoopCompleted.store(true, std::memory_order_release);
        LOGI("completed %lld/%lld loops at point B -> bit-exact outro passthrough (outroHead=%zu)",
             static_cast<long long>(gState.loopWraps),
             static_cast<long long>(gState.maxLoopWraps),
             gState.outroHeadBuf.size());
    };

    size_t remaining = static_cast<size_t>(len);
    size_t dstOff = 0;
    while (remaining > 0) {
        if (gState.drainingOutroHead) {
            if (gState.outroHeadCursor >= gState.outroHeadBuf.size()) {
                finishLoopToPassthrough();
                break;
            }
            const size_t avail = gState.outroHeadBuf.size() - gState.outroHeadCursor;
            const size_t chunk = (remaining < avail) ? remaining : avail;
            std::memcpy(rv + dstOff, gState.outroHeadBuf.data() + gState.outroHeadCursor, chunk);
            gState.outroHeadCursor += chunk;
            dstOff += chunk;
            remaining -= chunk;
            if (gState.outroHeadCursor >= gState.outroHeadBuf.size()) {
                finishLoopToPassthrough();
                break;
            }
            continue;
        }

        if (gState.ringCursor >= ringSize) {
            gState.ringCursor = 0;
            gState.loopWraps++;
            if (gState.maxLoopWraps > 0 && gState.loopWraps >= gState.maxLoopWraps) {
                if (!gState.outroHeadBuf.empty()) {
                    gState.drainingOutroHead = true;
                    gState.outroHeadCursor = 0;
                    continue;
                }
                finishLoopToPassthrough();
                break;
            }
        }

        // On the final finite loop, emit the original unbaked [B-15ms, B) tail so B->Outro is bit-exact!
        const bool isFinalLoop = (gState.maxLoopWraps > 0 && (gState.loopWraps + 1) >= gState.maxLoopWraps);
        const size_t rawTailLen = gState.rawTailBuf.size();
        const size_t rawTailStart = (isFinalLoop && rawTailLen > 0 && rawTailLen <= ringSize)
            ? (ringSize - rawTailLen)
            : ringSize;

        size_t chunk = 0;
        if (gState.ringCursor < rawTailStart) {
            const size_t avail = rawTailStart - gState.ringCursor;
            chunk = (remaining < avail) ? remaining : avail;
            std::memcpy(rv + dstOff, gState.ringBuf.data() + gState.ringCursor, chunk);
        } else {
            const size_t tailOff = gState.ringCursor - rawTailStart;
            const size_t avail = ringSize - gState.ringCursor;
            chunk = (remaining < avail) ? remaining : avail;
            std::memcpy(rv + dstOff, gState.rawTailBuf.data() + tailOff, chunk);
        }
        gState.ringCursor += chunk;
        dstOff += chunk;
        remaining -= chunk;

        if (gState.ringCursor >= ringSize) {
            gState.ringCursor = 0;
            gState.loopWraps++;
            if (gState.maxLoopWraps > 0 && gState.loopWraps >= gState.maxLoopWraps) {
                if (!gState.outroHeadBuf.empty()) {
                    gState.drainingOutroHead = true;
                    gState.outroHeadCursor = 0;
                    continue;
                }
                finishLoopToPassthrough();
                break;
            }
        }
    }
    gState.loopTotalBytesWritten += static_cast<uint64_t>(dstOff);
    if (gState.mode == kModeLooping) {
        const size_t displayCursor = gState.drainingOutroHead ? ringSize : gState.ringCursor;
        const int64_t displayUs = gState.loopBasePtsUs +
            static_cast<int64_t>((static_cast<double>(displayCursor) * 1000000.0) / bytesPerSec);
        gLoopDisplayPosMs.store(displayUs / 1000, std::memory_order_release);
    }
    return static_cast<int32_t>(dstOff);
}

/**
 * Enters MODE_LOOPING cleanly inside a packet straddling point B at offset [take],
 * guaranteeing zero waveform discontinuity on the VERY FIRST B->A jump regardless of
 * whether B lands near the start or end of the packet:
 *  - If take >= rem and preRoll is available: fade the end of rv[0..take) into preRoll[end]
 *    starting at w=0 inside rv, so rv[0] stays continuous with the previous packet and
 *    rv[take-1] meets ringBuf[0] (= A[0]) seamlessly.
 *  - Otherwise (rem > take or no preRoll): keep rv[0..take) untouched and fade the start of
 *    rv[take..len) from the original post-B audio into ringBuf[0..], so rv[0], rv[take], and
 *    rv[take+fade] are all sample-continuous.
 */
void enterLoopingAtPacketLocked(
    void* self,
    uint8_t* rv,
    int32_t len,
    int32_t* outLen,
    int64_t* outPtsUs,
    int64_t pts,
    size_t take,
    size_t xfBytes,
    int sr,
    const char* tag
) {
    const int bps = gState.bytesPerSample;
    const int bytesPerFrame = kChannels * bps;
    const size_t ulen = static_cast<size_t>(len);
    const size_t rem = (take < ulen) ? (ulen - take) : 0;

    // Save the exact original [B, B + rem) bytes already consumed from orig() so that
    // after N finite loops we can emit [B-15ms, B) + [B, B+rem) and hand off to orig()
    // at [B+rem, ...) with zero skipped samples and zero click!
    if (rem > 0) {
        gState.outroHeadBuf.assign(rv + take, rv + take + rem);
    } else {
        gState.outroHeadBuf.clear();
    }
    gState.outroHeadCursor = 0;
    gState.drainingOutroHead = false;

    const bool usePreFade = (take >= rem) &&
        (take >= static_cast<size_t>(bytesPerFrame) * 4) &&
        (gState.preRollBuf.size() >= static_cast<size_t>(bytesPerFrame) * 4);

    std::vector<uint8_t> origPostB;
    size_t postFadeBytes = 0;

    if (usePreFade) {
        size_t fadeBytes = std::min({take, gState.preRollBuf.size(), xfBytes});
        fadeBytes -= (fadeBytes % static_cast<size_t>(bytesPerFrame));
        const size_t fadeFrames = fadeBytes / static_cast<size_t>(bytesPerFrame);
        if (fadeFrames >= 2) {
            crossfadeFrames(
                rv + (take - fadeBytes),
                gState.preRollBuf.data() + (gState.preRollBuf.size() - fadeBytes),
                fadeFrames,
                bps
            );
        }
    } else if (rem >= static_cast<size_t>(bytesPerFrame) * 4) {
        postFadeBytes = std::min(rem, xfBytes);
        postFadeBytes -= (postFadeBytes % static_cast<size_t>(bytesPerFrame));
        if (postFadeBytes >= static_cast<size_t>(bytesPerFrame) * 2) {
            origPostB.assign(rv + take, rv + take + postFadeBytes);
        } else {
            postFadeBytes = 0;
        }
    }

    gState.mode = kModeLooping;
    gState.loopSelf = self;
    gState.ringCursor = 0;
    gState.loopBasePtsUs = gState.targetPtsAUs;
    gState.loopTotalBytesWritten = 0;
    gState.loopWraps = 0;
    gFastMode.store(kModeLooping, std::memory_order_release);
    gLoopCompleted.store(false, std::memory_order_release);
    LOGI("entered LOOPING (%s) at pts=%lld take=%zu rem=%zu fadeMode=%s (ringBytes=%zu, sr=%d, bps=%d, self=%p)",
         tag,
         static_cast<long long>(pts),
         take,
         rem,
         usePreFade ? "pre" : (postFadeBytes > 0 ? "post" : "none"),
         gState.ringBuf.size(),
         sr,
         bps,
         self);

    if (rem > 0) {
        const int32_t written = writeRingPacketLocked(
            rv + take,
            static_cast<int32_t>(rem),
            (take == 0) ? outPtsUs : nullptr
        );
        if (postFadeBytes > 0 && written > 0) {
            size_t effFadeBytes = std::min(postFadeBytes, static_cast<size_t>(written));
            effFadeBytes -= (effFadeBytes % static_cast<size_t>(bytesPerFrame));
            const size_t fadeFrames = effFadeBytes / static_cast<size_t>(bytesPerFrame);
            if (fadeFrames >= 2) {
                crossfadeFrames(origPostB.data(), rv + take, fadeFrames, bps);
                std::memcpy(rv + take, origPostB.data(), effFadeBytes);
            }
        }
        if (take == 0 && written > 0) {
            *outLen = written;
        } else if (take > 0 && written >= 0) {
            *outLen = static_cast<int32_t>(take) + written;
        }
    }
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
        const size_t minRingBytes = static_cast<size_t>(sr) * bytesPerFrame / 2; // 0.5s
        const size_t xfBytes = static_cast<size_t>((static_cast<int64_t>(sr) * kCrossfadeMs) / 1000) *
            static_cast<size_t>(bytesPerFrame);
        const int64_t pktDurUs =
            static_cast<int64_t>((static_cast<double>(len) * 1000000.0) / bytesPerSec);
        const int64_t pktEndUs = pts + pktDurUs;

        // If another CacheAudioOutput instance (e.g. pre-cache / old player) calls qss, ignore it
        if (gState.captureStarted && gState.captureSelf && self != gState.captureSelf) {
            return rv;
        }

        if (!gState.ringPreloaded) {
            // Compute exact target ring byte size from loopfinder's frame delta (clamp frames before multiply)
            const int64_t maxRingFrames = static_cast<int64_t>(sr) * kMaxRingSeconds;
            int64_t targetFrames = 0;
            if (gState.targetLoopFrames > 0) {
                targetFrames = std::min(gState.targetLoopFrames, maxRingFrames);
            } else if (gState.targetPtsBUs > gState.targetPtsAUs) {
                const int64_t diffUs = gState.targetPtsBUs - gState.targetPtsAUs;
                const double estFramesD = (static_cast<double>(diffUs) * static_cast<double>(sr)) / 1000000.0;
                targetFrames = (estFramesD >= static_cast<double>(maxRingFrames))
                    ? maxRingFrames
                    : static_cast<int64_t>(estFramesD);
            }
            const size_t targetRingBytes = (targetFrames > 0)
                ? static_cast<size_t>(targetFrames) * static_cast<size_t>(bytesPerFrame)
                : 0;

            if (!gState.captureStarted) {
                if (gState.preRollHasPrevPts &&
                    std::llabs(pts - gState.preRollExpectedNextPtsUs) > kSeekThresholdUs) {
                    gState.preRollBuf.clear();
                    gState.preRollHasPrevPts = false;
                }
                if (pktEndUs <= gState.targetPtsAUs) {
                    // Entirely before A -> feed rolling 15ms pre-roll buffer
                    appendPreRoll(gState.preRollBuf, rv, static_cast<size_t>(len), xfBytes);
                    gState.preRollExpectedNextPtsUs = pktEndUs;
                    gState.preRollHasPrevPts = true;
                    gMissedA.store(false, std::memory_order_release);
                    return rv;
                }
                if (pts <= gState.targetPtsAUs && pktEndUs > gState.targetPtsAUs) {
                    // Packet straddles exact point A -> split at exact frame offset!
                    const int64_t leadUs = gState.targetPtsAUs - pts;
                    const size_t leadFrames = static_cast<size_t>((leadUs * sr) / 1000000);
                    const size_t cutBytes = std::min(
                        leadFrames * static_cast<size_t>(bytesPerFrame),
                        static_cast<size_t>(len)
                    );
                    if (cutBytes > 0) {
                        appendPreRoll(gState.preRollBuf, rv, cutBytes, xfBytes);
                    }
                    gState.preRollHasPrevPts = false;
                    gState.captureStarted = true;
                    gState.captureSelf = self;
                    gState.captureExpectedNextPtsUs = pts;
                    gState.ringBuf.clear();
                    if (targetRingBytes > 0) {
                        gState.ringBuf.reserve(targetRingBytes);
                    }
                    const size_t keepBytes = static_cast<size_t>(len) - cutBytes;
                    if (keepBytes > 0) {
                        gState.ringBuf.assign(rv + cutBytes, rv + len);
                    }
                    gCaptureActive.store(true, std::memory_order_release);
                    gMissedA.store(false, std::memory_order_release);
                    LOGI("capture started (exact split) at pts=%lld cutBytes=%zu preRoll=%zu targetBytes=%zu self=%p",
                         static_cast<long long>(pts),
                         cutBytes,
                         gState.preRollBuf.size(),
                         targetRingBytes,
                         self);
                    return rv;
                }
                if (pts > gState.targetPtsAUs && pts <= gState.targetPtsAUs + 500000) {
                    // Point A fell on/near packet boundary
                    gState.preRollHasPrevPts = false;
                    gState.captureStarted = true;
                    gState.captureSelf = self;
                    gState.captureExpectedNextPtsUs = pts;
                    gState.ringBuf.clear();
                    if (targetRingBytes > 0) {
                        gState.ringBuf.reserve(targetRingBytes);
                    }
                    gState.ringBuf.assign(rv, rv + len);
                    gCaptureActive.store(true, std::memory_order_release);
                    gMissedA.store(false, std::memory_order_release);
                    LOGI("capture started (boundary) at pts=%lld preRoll=%zu targetBytes=%zu self=%p",
                         static_cast<long long>(pts),
                         gState.preRollBuf.size(),
                         targetRingBytes,
                         self);
                    return rv;
                }
                // Already past A + 500ms without capturing
                gState.preRollBuf.clear();
                gState.preRollHasPrevPts = false;
                gMissedA.store(true, std::memory_order_release);
                return rv;
            }

            // captureStarted == true: check for genuine seek
            if (pts < gState.targetPtsAUs - 200000) {
                LOGI("capture reset (pts=%lld < targetA=%lld)",
                     static_cast<long long>(pts),
                     static_cast<long long>(gState.targetPtsAUs));
                gState.ringBuf.clear();
                gState.preRollBuf.clear();
                gState.captureStarted = false;
                gState.captureSelf = nullptr;
                gCaptureActive.store(false, std::memory_order_release);
                gMissedA.store(false, std::memory_order_release);
                appendPreRoll(gState.preRollBuf, rv, static_cast<size_t>(len), xfBytes);
                gState.preRollExpectedNextPtsUs = pktEndUs;
                gState.preRollHasPrevPts = true;
                return rv;
            }
            const int64_t delta = pts - gState.captureExpectedNextPtsUs;
            if (delta < -200000 || delta > 2000000) {
                LOGI("capture seek reset at pts=%lld (prev=%lld, bytes=%zu)",
                     static_cast<long long>(pts),
                     static_cast<long long>(gState.captureExpectedNextPtsUs),
                     gState.ringBuf.size());
                gState.ringBuf.clear();
                gState.preRollBuf.clear();
                gState.preRollHasPrevPts = false;
                gState.captureStarted = false;
                gState.captureSelf = nullptr;
                gCaptureActive.store(false, std::memory_order_release);
                gMissedA.store(pts > gState.targetPtsAUs + 500000, std::memory_order_release);
                return rv;
            }
            gState.captureExpectedNextPtsUs = pts;

            // Append up to exact targetRingBytes (sample-accurate B boundary!)
            const size_t curSize = gState.ringBuf.size();
            const size_t need = (targetRingBytes > curSize) ? (targetRingBytes - curSize) : 0;
            if (targetRingBytes > 0 && static_cast<size_t>(len) < need) {
                gState.ringBuf.resize(curSize + static_cast<size_t>(len));
                std::memcpy(gState.ringBuf.data() + curSize, rv, static_cast<size_t>(len));
                return rv;
            }

            // Reached exact B (either inside this packet or right on its boundary)!
            const size_t take = (targetRingBytes > 0) ? std::min(need, static_cast<size_t>(len)) : 0;
            if (take > 0) {
                gState.ringBuf.resize(curSize + take);
                std::memcpy(gState.ringBuf.data() + curSize, rv, take);
            }

            if (gState.ringBuf.size() < minRingBytes) {
                LOGW("captured ring too short (%zu < %zu), resetting capture",
                     gState.ringBuf.size(), minRingBytes);
                gState.ringBuf.clear();
                gState.preRollBuf.clear();
                gState.preRollHasPrevPts = false;
                gState.captureStarted = false;
                gState.captureSelf = nullptr;
                gCaptureActive.store(false, std::memory_order_release);
                return rv;
            }

            // Bake smooth 15ms cosine pre-roll crossfade into ringBuf tail (saving raw tail for B->Outro!)
            bakeTailCrossfade(gState.ringBuf, gState.preRollBuf, gState.bytesPerSample, &gState.rawTailBuf);

            enterLoopingAtPacketLocked(self, rv, len, outLen, outPtsUs, pts, take, xfBytes, sr, "exact B");
            return rv;
        }

        // ringPreloaded == true: mark captureActive as soon as pts enters [A, B)
        gCaptureActive.store(pts >= gState.targetPtsAUs, std::memory_order_release);
        gMissedA.store(false, std::memory_order_release);

        // Trigger LOOPING when packet straddles or crosses targetPtsBUs (zero overshoot!)
        if (pktEndUs >= gState.targetPtsBUs &&
            pts <= gState.targetPtsBUs + 2000000 &&
            gState.ringBuf.size() >= minRingBytes) {
            size_t take = 0;
            if (pts < gState.targetPtsBUs) {
                const int64_t leadUs = gState.targetPtsBUs - pts;
                const size_t leadFrames = static_cast<size_t>((leadUs * sr) / 1000000);
                take = std::min(
                    leadFrames * static_cast<size_t>(bytesPerFrame),
                    static_cast<size_t>(len)
                );
            }
            enterLoopingAtPacketLocked(self, rv, len, outLen, outPtsUs, pts, take, xfBytes, sr, "preloaded exact B");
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
    gState.preRollBuf.clear();
    gState.preRollBuf.shrink_to_fit();
    gState.preRollHasPrevPts = false;
    gState.rawTailBuf.clear();
    gState.rawTailBuf.shrink_to_fit();
    gState.outroHeadBuf.clear();
    gState.outroHeadBuf.shrink_to_fit();
    gState.outroHeadCursor = 0;
    gState.drainingOutroHead = false;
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
    gState.outroHeadBuf.clear();
    gState.outroHeadCursor = 0;
    gState.drainingOutroHead = false;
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
    JNIEnv*, jclass, jlong ptsAUs, jlong ptsBUs, jlong loopFrames, jint sampleRate
) {
    std::lock_guard<std::mutex> lock(gMutex);
    closeRecFileLocked();
    if (sampleRate >= 8000 && sampleRate <= 192000) {
        gState.sampleRate = sampleRate;
    }
    gState.targetPtsAUs = ptsAUs;
    gState.targetPtsBUs = ptsBUs;
    gState.targetLoopFrames = (loopFrames > 0) ? loopFrames : 0;
    gState.ringPreloaded = false;
    gState.captureStarted = false;
    gState.captureSelf = nullptr;
    gState.loopSelf = nullptr;
    gState.captureExpectedNextPtsUs = 0;
    gState.preRollExpectedNextPtsUs = 0;
    gState.preRollHasPrevPts = false;
    gState.preRollBuf.clear();
    gState.ringBuf.clear();
    gState.rawTailBuf.clear();
    gState.outroHeadBuf.clear();
    gState.outroHeadCursor = 0;
    gState.drainingOutroHead = false;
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
    LOGI("armed capture: ptsA=%lld ptsB=%lld loopFrames=%lld sr=%d",
         static_cast<long long>(ptsAUs),
         static_cast<long long>(ptsBUs),
         static_cast<long long>(gState.targetLoopFrames),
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
    const int64_t maxFrames = static_cast<int64_t>(sr) * kMaxRingSeconds;
    if (frameCount <= 0 || frameCount > maxFrames) {
        env->ReleaseStringUTFChars(jFilePath, path);
        return JNI_FALSE;
    }
    const size_t reqBytes = static_cast<size_t>(frameCount) * static_cast<size_t>(bytesPerFrame);

    FILE* fp = std::fopen(path, "rb");
    env->ReleaseStringUTFChars(jFilePath, path);
    if (!fp) return JNI_FALSE;

    std::vector<uint8_t> buf(reqBytes);
    if (fseeko(fp, static_cast<off_t>(startFrame) * bytesPerFrame, SEEK_SET) != 0) {
        std::fclose(fp);
        return JNI_FALSE;
    }
    const size_t got = std::fread(buf.data(), 1, reqBytes, fp);
    const size_t alignedGot = got - (got % static_cast<size_t>(bytesPerFrame));
    if (alignedGot < static_cast<size_t>(sr) * bytesPerFrame / 2) {
        std::fclose(fp);
        return JNI_FALSE;
    }
    buf.resize(alignedGot);

    // Read 15ms pre-roll right before startFrame and bake smooth cosine crossfade into ring tail
    std::vector<uint8_t> loadedPreRoll;
    std::vector<uint8_t> loadedRawTail;
    const int64_t xfFrames = (static_cast<int64_t>(sr) * kCrossfadeMs) / 1000;
    const int64_t preFrames = std::min(startFrame, xfFrames);
    if (preFrames >= 4) {
        const size_t preBytes = static_cast<size_t>(preFrames) * static_cast<size_t>(bytesPerFrame);
        loadedPreRoll.resize(preBytes);
        if (fseeko(fp, static_cast<off_t>(startFrame - preFrames) * bytesPerFrame, SEEK_SET) == 0) {
            const size_t gotPre = std::fread(loadedPreRoll.data(), 1, preBytes, fp);
            const size_t alignedPre = gotPre - (gotPre % static_cast<size_t>(bytesPerFrame));
            loadedPreRoll.resize(alignedPre);
            bakeTailCrossfade(buf, loadedPreRoll, bps, &loadedRawTail);
        } else {
            loadedPreRoll.clear();
        }
    }
    std::fclose(fp);

    std::lock_guard<std::mutex> lock(gMutex);
    closeRecFileLocked();
    gState.sampleRate = sr;
    gState.bytesPerSample = bps;
    gState.targetPtsAUs = ptsAUs;
    gState.targetPtsBUs = ptsBUs;
    gState.targetLoopFrames = frameCount;
    gState.preRollHasPrevPts = false;
    gState.preRollBuf = std::move(loadedPreRoll);
    gState.ringBuf = std::move(buf);
    gState.rawTailBuf = std::move(loadedRawTail);
    gState.outroHeadBuf.clear();
    gState.outroHeadCursor = 0;
    gState.drainingOutroHead = false;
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
