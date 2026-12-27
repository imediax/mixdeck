#pragma once

#include <atomic>
#include <cstdint>
#include <memory>
#include <mutex>

#include <oboe/Oboe.h>

#include "deck_engine.h"

namespace mixdeck {

/**
 * Dual-deck Oboe audio engine.
 * onAudioReady executes strictly zero-alloc, zero-lock, zero-IO DSP mixing.
 */
class AudioEngine : public oboe::AudioStreamDataCallback, public oboe::AudioStreamErrorCallback {
public:
    AudioEngine();
    ~AudioEngine() override;

    AudioEngine(const AudioEngine&) = delete;
    AudioEngine& operator=(const AudioEngine&) = delete;

    bool start();
    void stop();

    DeckEngine& deck(int index) noexcept { return index == 0 ? deckA_ : deckB_; }

    void setChannelVolume(int deckIndex, float volume) noexcept;
    void setCrossfader(float position) noexcept; // 0 = A, 0.5 = center, 1 = B
    void setCrossfaderCurve(int curveId) noexcept; // 0 = smooth, 1 = linear, 2 = sharp cut
    void setMasterDeck(int deckIndex) noexcept;
    void setSyncMode(int modeId) noexcept; // 0 = BPM, 1 = GRID
    void setDeckSyncEnabled(int deckIndex, bool enabled) noexcept;

    // Telemetry packed into primitive double array (zero allocations, exact 53-bit frame precision)
    void fillTelemetry(double* outArray, int length) const noexcept;

    // Oboe callbacks
    oboe::DataCallbackResult onAudioReady(
        oboe::AudioStream* audioStream,
        void* audioData,
        int32_t numFrames) override;

    void onErrorAfterClose(oboe::AudioStream* audioStream, oboe::Result error) override;

private:
    static constexpr int32_t kMaxBlockFrames = 4096;

    void computeCrossfaderGains(float xf, int curve, float& gainA, float& gainB) const noexcept;
    void updateSyncCoordinator() noexcept;

    std::mutex streamMutex_;
    std::shared_ptr<oboe::AudioStream> stream_;
    std::atomic<bool> started_{false};

    DeckEngine deckA_{0};
    DeckEngine deckB_{1};

    // Pre-allocated real-time scratch buffers (zero heap allocation inside onAudioReady)
    float deckABuf_[kMaxBlockFrames * kChannels]{};
    float deckBBuf_[kMaxBlockFrames * kChannels]{};

    std::atomic<float> channelVol_[2]{0.85f, 0.85f};
    std::atomic<float> crossfader_{0.5f};
    std::atomic<int32_t> crossfaderCurve_{0};
    std::atomic<int32_t> masterDeck_{0};
    std::atomic<int32_t> syncMode_{1}; // GRID default
    std::atomic<bool> deckSynced_[2]{false, false};

    std::atomic<float> masterVuLeft_{0.0f};
    std::atomic<float> masterVuRight_{0.0f};
};

} // namespace mixdeck
