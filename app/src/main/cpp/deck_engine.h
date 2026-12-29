#pragma once

#include <array>
#include <atomic>
#include <cstdint>
#include <memory>
#include <string>
#include <thread>

#include "SoundTouch.h"
#include "pcm_mmap_source.h"
#include "spsc_ring_buffer.h"

namespace mixdeck {

constexpr int32_t kCanonicalSampleRate = 44100;
constexpr int32_t kChannels = 2;

enum class DeckCommandType : int32_t {
    PLAY = 0,
    PAUSE = 1,
    SEEK = 2,
    SET_CUE_HOLD = 3,
    SET_LOOP = 4,
    CLEAR_LOOP = 5,
    SWAP_SOURCE = 6,
    SWAP_STEMS = 7,
    CLEAR_STEMS = 8,
    CLEAR_INTERNAL_STEMS = 9,
};

struct DeckCommand {
    DeckCommandType type = DeckCommandType::PAUSE;
    int64_t frameArg = 0;
    int64_t frameArg2 = 0;
    int32_t intArg = 0;
    float floatArg = 0.0f;
};

struct DeckTelemetrySnapshot {
    int64_t playheadFrame = 0;
    int64_t totalFrames = 0;
    int64_t cueFrame = 0;
    bool isPlaying = false;
    bool stemsActive = false;
    bool loopActive = false;
    int64_t loopStartFrame = 0;
    int64_t loopEndFrame = 0;
    float effectiveRatio = 1.0f;
    float effectiveBpm = 0.0f;
    float beatPhase = 0.0f;
    int32_t barBeatIndex = 0;
    float vuLeft = 0.0f;
    float vuRight = 0.0f;
};

/**
 * Single DJ deck running PCM mmap reading, stem summing, SoundTouch WSOLA time-stretching,
 * vinyl scratch cubic bypass, and beat-synced loop wrapping on a dedicated high-priority
 * feeder thread, feeding a lock-free SPSC ring buffer read inside Oboe's onAudioReady.
 */
class DeckEngine {
public:
    explicit DeckEngine(int deckIndex);
    ~DeckEngine();

    DeckEngine(const DeckEngine&) = delete;
    DeckEngine& operator=(const DeckEngine&) = delete;

    void startFeeder();
    void stopFeeder();

    // Non-realtime control calls (safe from JNI / Kotlin control threads)
    bool loadTrackPcm(const std::string& pcmPath);
    bool hotSwapStems(const std::array<std::string, 4>& wavPaths);
    bool hotSwapWindowedStems(const std::array<std::string, 4>& wavPaths, int64_t windowStartFrame);
    void clearStems();
    void clearWindowedStemsIfInternal();

    void play();
    void pause();
    void seekToFrame(int64_t frame, bool quantizeIfGrid = false);
    void setCueFrame(int64_t frame);
    void setCuePreview(bool holding);

    void setTempoSlider(float sliderNormalized); // -1..+1
    void setPitchRange(float percent);           // 0.08, 0.16, 0.50
    void setKeyLock(bool enabled);
    void setPitchSemiTones(float semiTones);
    void setAutoTempoOverride(bool active, float ratio);
    void setBeatGrid(double bpm, int64_t downbeatFrame);

    // STRICT REAL-TIME SPSC helpers (sole producer: AudioEngine::onAudioReady)
    void rtPlay() noexcept;
    void rtPause() noexcept;
    void rtSeekToFrame(int64_t frame) noexcept;
    void rtSetLoop(int64_t startFrame, int64_t endFrame) noexcept;
    void rtClearLoop() noexcept;
    void rtClearWindowedStemsIfInternal() noexcept;
    bool hasUserFullStems() const noexcept { return hasStemsLoaded_.load(std::memory_order_acquire); }
    bool keyLockEnabled() const noexcept { return keyLock_.load(std::memory_order_acquire); }
    void resetStemsNeutral() noexcept;

    void setSyncParams(bool synced, float externalTargetRatio);
    void setPitchBendNudge(float nudgeRatio);
    void setScratchState(bool touching, float velocityRatio);

    void setStemGain(int stemIndex, float gain);
    void setStemMuted(int stemIndex, bool muted);
    void setStemSolo(int stemIndex, bool solo);
    void setStemsActive(bool active);

    void setLoop(int64_t startFrame, int64_t endFrame, float bars);
    void clearLoop();

    // Called from AudioEngine coordinator to push sync target/nudge from master clock
    void setSyncMicroNudge(float ratioOverride, bool active, float nudgeDelta);
    void setStreamActive(bool active) noexcept { streamActive_.store(active, std::memory_order_release); }

    // STRICT REAL-TIME CALL: zero alloc, zero locks, called from Oboe onAudioReady
    void readAudio(float* interleavedOut, int32_t numFrames) noexcept;
    void setVuLevels(float left, float right) noexcept {
        vuLeft_.store(left, std::memory_order_relaxed);
        vuRight_.store(right, std::memory_order_relaxed);
    }

    // State reads for cross-deck sync and telemetry
    bool isPlaying() const noexcept { return isPlaying_.load(std::memory_order_acquire); }
    int64_t playheadFrame() const noexcept { return playheadFrame_.load(std::memory_order_acquire); }
    int64_t totalFrames() const noexcept { return totalFrames_.load(std::memory_order_acquire); }
    double baseBpm() const noexcept { return baseBpm_.load(std::memory_order_acquire); }
    int64_t downbeatFrame() const noexcept { return downbeatFrame_.load(std::memory_order_acquire); }
    float effectiveRatio() const noexcept { return effectiveRatio_.load(std::memory_order_acquire); }
    float effectiveBpm() const noexcept {
        const double b = baseBpm_.load(std::memory_order_relaxed);
        return b > 0.0 ? static_cast<float>(b * effectiveRatio_.load(std::memory_order_relaxed)) : 0.0f;
    }

    DeckTelemetrySnapshot snapshotTelemetry() const noexcept;

private:
    static constexpr size_t kRingFloats = 32768; // 16,384 stereo frames (~371 ms)
    static constexpr size_t kTargetFillFrames = 2560; // ~58 ms cushion for smooth WSOLA
    static constexpr size_t kFeedChunkFrames = 512;
    static constexpr int kCrossfadeFrames = 64;
    static constexpr int kLoopFadeFrames = 32;

    void feederLoop();
    void processCommands();
    void handleCommand(const DeckCommand& cmd);
    void reclaimRetiredSources();
    void requestOutputFlush();
    void applySoundTouchParams(float ratio, bool keyLock, float pitchSemiTones);
    void readSourceStereoFrame(int64_t frameIdx, float& outL, float& outR, bool useStems) noexcept;
    void readSourceInterpolated(double framePos, float& outL, float& outR, bool useStems) noexcept;
    void produceChunk(bool wasPlaying);

    const int deckIndex_;
    std::atomic<bool> running_{false};
    std::atomic<bool> streamActive_{false};
    std::thread feederThread_;

    // Lock-free audio ring buffer (producer: feeder thread, consumer: Oboe callback)
    SpscRingBuffer<float, kRingFloats> audioRing_;
    std::atomic<bool> flushPending_{false};

    // Dedicated SPSC command queues: JNI/Kotlin thread vs RT Oboe callback
    SpscRingBuffer<DeckCommand, 128> commandQueue_;
    SpscRingBuffer<DeckCommand, 32> rtCommandQueue_;

    // Pending/active/retired mmap handoff slots (non-RT reclamation on JNI thread)
    std::atomic<PcmMmapSource*> pendingSource_{nullptr};
    std::atomic<PcmMmapSource*> retiredSource_{nullptr};
    PcmMmapSource* activeSource_ = nullptr; // owned exclusively by feeder while active

    std::atomic<StemMmapSet*> pendingStems_{nullptr};
    std::atomic<StemMmapSet*> retiredStems_{nullptr};
    StemMmapSet* activeStems_ = nullptr; // owned exclusively by feeder while active

    // Crossfade transition state (feeder thread only)
    int stemCrossfadeRemaining_ = 0;
    bool stemCrossfadeTargetUseStems_ = false;
    bool clearingInternalStems_ = false;
    int internalFadeRemaining_ = 0;
    int seekCrossfadeRemaining_ = 0;
    float seekFadeOutL_ = 0.0f;
    float seekFadeOutR_ = 0.0f;

    // SoundTouch instance (feeder thread ONLY!)
    soundtouch::SoundTouch soundTouch_;
    bool lastKeyLock_ = true;
    float lastAppliedRatio_ = 1.0f;
    float lastPitchSemiTones_ = 0.0f;

    // Pre-allocated feeder scratch buffers
    float rawBuffer_[kFeedChunkFrames * kChannels]{};
    float stretchedBuffer_[kFeedChunkFrames * kChannels * 4]{};

    // Feeder playback position
    double feederPos_ = 0.0;
    bool feederPlaying_ = false;
    bool feederScratching_ = false;
    float scratchInertia_ = 0.0f;
    bool loopActive_ = false;
    int64_t loopStart_ = 0;
    int64_t loopEnd_ = 0;
    int64_t pendingSeekFrame_ = -1;

    // Atomic parameters written by Kotlin/JNI
    std::atomic<bool> isPlaying_{false};
    std::atomic<bool> cueHolding_{false};
    std::atomic<int64_t> playheadFrame_{0};
    std::atomic<int64_t> totalFrames_{0};
    std::atomic<int64_t> cueFrame_{0};

    std::atomic<float> tempoSlider_{0.0f};
    std::atomic<float> pitchRange_{0.08f};
    std::atomic<bool> keyLock_{true};
    std::atomic<float> pitchSemiTones_{0.0f};
    std::atomic<bool> autoTempoActive_{false};
    std::atomic<float> autoTempoRatio_{1.0f};
    std::atomic<double> baseBpm_{0.0};
    std::atomic<int64_t> downbeatFrame_{0};

    std::atomic<bool> syncActive_{false};
    std::atomic<float> syncRatioOverride_{1.0f};
    std::atomic<float> syncMicroNudge_{0.0f};
    std::atomic<float> pitchBendNudge_{0.0f};
    std::atomic<float> effectiveRatio_{1.0f};

    std::atomic<bool> scratchTouching_{false};
    std::atomic<float> scratchVelocity_{0.0f};

    std::atomic<float> stemGains_[4]{1.0f, 1.0f, 1.0f, 1.0f};
    std::atomic<uint32_t> stemMutedMask_{0};
    std::atomic<uint32_t> stemSoloMask_{0};
    std::atomic<bool> stemsActive_{false};
    std::atomic<bool> hasStemsLoaded_{false};
    std::atomic<bool> hasInternalWindowStems_{false};
    std::atomic<bool> internalWindowStemsActive_{false};

    std::atomic<bool> loopActiveAtomic_{false};
    std::atomic<int64_t> loopStartAtomic_{0};
    std::atomic<int64_t> loopEndAtomic_{0};

    std::atomic<float> vuLeft_{0.0f};
    std::atomic<float> vuRight_{0.0f};
};

} // namespace mixdeck
