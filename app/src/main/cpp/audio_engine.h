#pragma once

#include <array>
#include <atomic>
#include <cstdint>
#include <memory>
#include <mutex>

#include <oboe/Oboe.h>

#include "automix_engine.h"
#include "deck_engine.h"
#include "dsp_filters.h"
#include "dsp_fx.h"
#include "spsc_ring_buffer.h"

namespace mixdeck {

/**
 * Dual-deck Oboe audio engine.
 * onAudioReady executes strictly zero-alloc, zero-lock, zero-IO DSP mixing:
 *  - Per-deck 3-band LR4 full-kill EQ
 *  - Per-deck bipolar resonant SVF LPF/HPF filter
 *  - Per-deck pre/post-fader FX (Echo, Flanger, Reverb, Slip-mode Beat Roll)
 *  - 3-curve Crossfader + Soft-knee tanh Master Limiter
 *  - Lock-free SPSC PCM16 Recording Ring Buffer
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

    void playBoth() noexcept;
    void pauseBoth() noexcept;

    void setChannelVolume(int deckIndex, float volume) noexcept;
    void setCrossfader(float position) noexcept;
    void setCrossfaderCurve(int curveId) noexcept;
    void setMasterDeck(int deckIndex) noexcept;
    void setSyncMode(int modeId) noexcept;
    void setDeckSyncEnabled(int deckIndex, bool enabled) noexcept;

    // EQ & Filter controls
    void setEq(int deckIndex, float low, float mid, float high) noexcept;
    void setEqKill(int deckIndex, bool lowKill, bool midKill, bool highKill) noexcept;
    void setFilter(int deckIndex, float value) noexcept;

    // Live FX controls
    void setFxParams(int deckIndex, int fxType, bool enabled, float xParam, float yWetDry, float beatDiv, bool targetMaster) noexcept;

    // AutoMix real-time automation controls
    void setDeckPitchSemiTones(int deckIndex, float semiTones) noexcept;
    void setDeckAutoGainTrim(int deckIndex, float trimLinear) noexcept;
    void armAutoMix(const AutoMixSpec& spec) noexcept;
    bool upgradeAutoMixStems(int32_t recipe, bool useStemsOut, bool useStemsIn) noexcept;
    void cancelAutoMix() noexcept;

    // Master lock-free recording
    void startRecording() noexcept;
    void stopRecording() noexcept;
    int32_t drainRecordingPcm(int16_t* dst, int32_t maxSamples) noexcept;
    int64_t recordingFramesWritten() const noexcept {
        return recordingFrames_.load(std::memory_order_relaxed);
    }

    void fillTelemetry(double* outArray, int length) const noexcept;

    oboe::DataCallbackResult onAudioReady(
        oboe::AudioStream* audioStream,
        void* audioData,
        int32_t numFrames) override;

    void onErrorAfterClose(oboe::AudioStream* audioStream, oboe::Result error) override;

private:
    static constexpr int32_t kMaxBlockFrames = 4096;
    static constexpr size_t kRecordRingSamples = 524288; // ~5.94s stereo PCM16 cushion

    void computeCrossfaderGains(float xf, int curve, float& gainA, float& gainB) const noexcept;
    void updateSyncCoordinator() noexcept;

    std::mutex streamMutex_;
    std::shared_ptr<oboe::AudioStream> stream_;
    std::atomic<bool> started_{false};

    DeckEngine deckA_{0};
    DeckEngine deckB_{1};

    // Pre-allocated real-time DSP modules (zero heap alloc inside onAudioReady)
    LinkwitzRileyEq3 eq_[2];
    BipolarSvfFilter filter_[2];
    DeckFxUnit fx_[2];

    float deckABuf_[kMaxBlockFrames * kChannels]{};
    float deckBBuf_[kMaxBlockFrames * kChannels]{};
    int16_t recordScratch_[kMaxBlockFrames * kChannels]{};

    // Lock-free recording buffer (producer: onAudioReady, consumer: Kotlin IO drain thread)
    SpscRingBuffer<int16_t, kRecordRingSamples> recordRing_;
    std::atomic<bool> recordingActive_{false};
    std::atomic<int64_t> recordingFrames_{0};

    std::atomic<float> channelVol_[2]{0.85f, 0.85f};
    std::atomic<float> autoGainTrim_[2]{1.0f, 1.0f};
    float smoothedAutoTrim_[2]{1.0f, 1.0f};
    std::atomic<float> eqLow_[2]{0.5f, 0.5f};
    std::atomic<float> eqMid_[2]{0.5f, 0.5f};
    std::atomic<float> eqHigh_[2]{0.5f, 0.5f};
    std::atomic<uint32_t> eqKillMask_[2]{0, 0}; // bit0=low, bit1=mid, bit2=high
    std::atomic<float> filterVal_[2]{0.5f, 0.5f};

    std::atomic<int32_t> fxType_[2]{0, 0};
    std::atomic<bool> fxEnabled_[2]{false, false};
    std::atomic<float> fxX_[2]{0.5f, 0.5f};
    std::atomic<float> fxY_[2]{0.0f, 0.0f};
    std::atomic<float> fxBeatDiv_[2]{0.5f, 0.5f};
    std::atomic<bool> fxTargetMaster_[2]{false, false};

    std::atomic<float> crossfader_{0.5f};
    std::atomic<int32_t> crossfaderCurve_{0};
    std::atomic<int32_t> masterDeck_{0};
    std::atomic<int32_t> syncMode_{1};
    std::atomic<bool> deckSynced_[2]{false, false};

    std::atomic<float> masterVuLeft_{0.0f};
    std::atomic<float> masterVuRight_{0.0f};

    AutoMixEngine autoMix_;
};

} // namespace mixdeck
