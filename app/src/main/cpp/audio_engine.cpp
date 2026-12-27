#include "audio_engine.h"

#include <algorithm>
#include <android/log.h>
#include <cmath>
#include <cstring>

namespace mixdeck {

namespace {
constexpr const char* kTag = "MixDeckAudio";
constexpr float kPiHalf = 1.5707963267948966f;

inline int16_t floatToPcm16(float v) noexcept {
    const float c = std::clamp(v, -1.0f, 1.0f);
    return static_cast<int16_t>(std::lrintf(c * 32767.0f));
}
} // namespace

AudioEngine::AudioEngine() {
    eq_[0].init(static_cast<float>(kCanonicalSampleRate));
    eq_[1].init(static_cast<float>(kCanonicalSampleRate));
    deckA_.startFeeder();
    deckB_.startFeeder();
}

AudioEngine::~AudioEngine() {
    stop();
    deckA_.stopFeeder();
    deckB_.stopFeeder();
}

bool AudioEngine::start() {
    std::lock_guard<std::mutex> lock(streamMutex_);
    if (stream_) {
        if (stream_->getState() == oboe::StreamState::Started) {
            return true;
        }
        stream_->close();
        stream_.reset();
    }

    oboe::AudioStreamBuilder builder;
    builder.setDirection(oboe::Direction::Output)
           ->setPerformanceMode(oboe::PerformanceMode::LowLatency)
           ->setSharingMode(oboe::SharingMode::Exclusive)
           ->setFormat(oboe::AudioFormat::Float)
           ->setChannelCount(oboe::ChannelCount::Stereo)
           ->setSampleRate(kCanonicalSampleRate)
           ->setSampleRateConversionQuality(oboe::SampleRateConversionQuality::Medium)
           ->setDataCallback(this)
           ->setErrorCallback(this);

    oboe::Result result = builder.openStream(stream_);
    if (result != oboe::Result::OK) {
        __android_log_print(ANDROID_LOG_WARN, kTag, "Exclusive stream failed (%s), falling back to Shared",
                            oboe::convertToText(result));
        builder.setSharingMode(oboe::SharingMode::Shared);
        result = builder.openStream(stream_);
        if (result != oboe::Result::OK) {
            __android_log_print(ANDROID_LOG_ERROR, kTag, "Failed to open Oboe stream: %s",
                                oboe::convertToText(result));
            return false;
        }
    }

    deckA_.setStreamActive(true);
    deckB_.setStreamActive(true);

    result = stream_->requestStart();
    if (result != oboe::Result::OK) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "Failed to start Oboe stream: %s",
                            oboe::convertToText(result));
        deckA_.setStreamActive(false);
        deckB_.setStreamActive(false);
        stream_->close();
        stream_.reset();
        return false;
    }

    started_.store(true, std::memory_order_release);
    __android_log_print(ANDROID_LOG_INFO, kTag,
                        "Oboe started: sr=%d burst=%d api=%s sharing=%s",
                        stream_->getSampleRate(),
                        stream_->getFramesPerBurst(),
                        oboe::convertToText(stream_->getAudioApi()),
                        oboe::convertToText(stream_->getSharingMode()));
    return true;
}

void AudioEngine::stop() {
    std::lock_guard<std::mutex> lock(streamMutex_);
    started_.store(false, std::memory_order_release);
    deckA_.setStreamActive(false);
    deckB_.setStreamActive(false);
    if (stream_) {
        stream_->requestStop();
        stream_->close();
        stream_.reset();
    }
}

void AudioEngine::onErrorAfterClose(oboe::AudioStream* /*audioStream*/, oboe::Result error) {
    __android_log_print(ANDROID_LOG_WARN, kTag, "Oboe stream error after close: %s — restarting",
                        oboe::convertToText(error));
    if (started_.load(std::memory_order_acquire)) {
        start();
    }
}

void AudioEngine::playBoth() noexcept {
    deckA_.play();
    deckB_.play();
}

void AudioEngine::pauseBoth() noexcept {
    deckA_.pause();
    deckB_.pause();
}

void AudioEngine::setChannelVolume(int deckIndex, float volume) noexcept {
    if (deckIndex < 0 || deckIndex > 1) return;
    channelVol_[deckIndex].store(std::clamp(volume, 0.0f, 1.5f), std::memory_order_relaxed);
}

void AudioEngine::setCrossfader(float position) noexcept {
    crossfader_.store(std::clamp(position, 0.0f, 1.0f), std::memory_order_relaxed);
}

void AudioEngine::setCrossfaderCurve(int curveId) noexcept {
    crossfaderCurve_.store(std::clamp(curveId, 0, 2), std::memory_order_relaxed);
}

void AudioEngine::setMasterDeck(int deckIndex) noexcept {
    masterDeck_.store(deckIndex == 1 ? 1 : 0, std::memory_order_relaxed);
}

void AudioEngine::setSyncMode(int modeId) noexcept {
    syncMode_.store(modeId == 0 ? 0 : 1, std::memory_order_relaxed);
}

void AudioEngine::setDeckSyncEnabled(int deckIndex, bool enabled) noexcept {
    if (deckIndex < 0 || deckIndex > 1) return;
    deckSynced_[deckIndex].store(enabled, std::memory_order_relaxed);
    if (!enabled) {
        deck(deckIndex).setSyncMicroNudge(1.0f, false, 0.0f);
    }
}

void AudioEngine::setEq(int deckIndex, float low, float mid, float high) noexcept {
    if (deckIndex < 0 || deckIndex > 1) return;
    eqLow_[deckIndex].store(std::clamp(low, 0.0f, 1.0f), std::memory_order_relaxed);
    eqMid_[deckIndex].store(std::clamp(mid, 0.0f, 1.0f), std::memory_order_relaxed);
    eqHigh_[deckIndex].store(std::clamp(high, 0.0f, 1.0f), std::memory_order_relaxed);
}

void AudioEngine::setEqKill(int deckIndex, bool lowKill, bool midKill, bool highKill) noexcept {
    if (deckIndex < 0 || deckIndex > 1) return;
    const uint32_t mask = (lowKill ? 1u : 0u) | (midKill ? 2u : 0u) | (highKill ? 4u : 0u);
    eqKillMask_[deckIndex].store(mask, std::memory_order_relaxed);
}

void AudioEngine::setFilter(int deckIndex, float value) noexcept {
    if (deckIndex < 0 || deckIndex > 1) return;
    filterVal_[deckIndex].store(std::clamp(value, 0.0f, 1.0f), std::memory_order_relaxed);
}

void AudioEngine::setFxParams(int deckIndex, int fxType, bool enabled, float xParam, float yWetDry, float beatDiv, bool targetMaster) noexcept {
    if (deckIndex < 0 || deckIndex > 1) return;
    fxType_[deckIndex].store(std::clamp(fxType, 0, 4), std::memory_order_relaxed);
    fxEnabled_[deckIndex].store(enabled, std::memory_order_relaxed);
    fxX_[deckIndex].store(std::clamp(xParam, 0.0f, 1.0f), std::memory_order_relaxed);
    fxY_[deckIndex].store(std::clamp(yWetDry, 0.0f, 1.0f), std::memory_order_relaxed);
    fxBeatDiv_[deckIndex].store(std::clamp(beatDiv, 0.125f, 1.0f), std::memory_order_relaxed);
    fxTargetMaster_[deckIndex].store(targetMaster, std::memory_order_relaxed);
}

void AudioEngine::setDeckPitchSemiTones(int deckIndex, float semiTones) noexcept {
    if (deckIndex < 0 || deckIndex > 1) return;
    deck(deckIndex).setPitchSemiTones(semiTones);
}

void AudioEngine::setDeckAutoGainTrim(int deckIndex, float trimLinear) noexcept {
    if (deckIndex < 0 || deckIndex > 1) return;
    autoGainTrim_[deckIndex].store(std::clamp(trimLinear, 0.25f, 2.0f), std::memory_order_relaxed);
}

void AudioEngine::armAutoMix(const AutoMixSpec& spec) noexcept {
    autoMix_.arm(spec);
}

void AudioEngine::upgradeAutoMixStems(int32_t recipe, bool useStemsOut, bool useStemsIn) noexcept {
    autoMix_.upgradeStems(recipe, useStemsOut, useStemsIn);
}

void AudioEngine::cancelAutoMix() noexcept {
    const int32_t prevState = autoMix_.state();
    const AutoMixSpec spec = autoMix_.currentSpecSnapshot();
    autoMix_.cancel();
    deckA_.setAutoTempoOverride(false, 1.0f);
    deckB_.setAutoTempoOverride(false, 1.0f);
    if (prevState == static_cast<int32_t>(AutoMixEngineState::ARMED) ||
        prevState == static_cast<int32_t>(AutoMixEngineState::RUNNING)) {
        if (spec.useOutLoopRescue) {
            deck(spec.outDeck).clearLoop();
        }
        deck(spec.outDeck).clearWindowedStemsIfInternal();
        deck(spec.inDeck).clearWindowedStemsIfInternal();
        if (spec.recipe == static_cast<int32_t>(AutoMixRecipeId::ECHO_OUT) ||
            spec.recipe == static_cast<int32_t>(AutoMixRecipeId::STEM_DRUM_BRIDGE)) {
            fxEnabled_[spec.outDeck].store(false, std::memory_order_relaxed);
            fxY_[spec.outDeck].store(0.0f, std::memory_order_relaxed);
        }
        if (prevState == static_cast<int32_t>(AutoMixEngineState::ARMED)) {
            deck(spec.inDeck).setPitchSemiTones(0.0f);
        }
    }
}

void AudioEngine::startRecording() noexcept {
    recordingFrames_.store(0, std::memory_order_relaxed);
    recordingActive_.store(true, std::memory_order_release);
}

void AudioEngine::stopRecording() noexcept {
    recordingActive_.store(false, std::memory_order_release);
}

int32_t AudioEngine::drainRecordingPcm(int16_t* dst, int32_t maxSamples) noexcept {
    if (!dst || maxSamples <= 0) return 0;
    return static_cast<int32_t>(recordRing_.read(dst, static_cast<size_t>(maxSamples)));
}

void AudioEngine::computeCrossfaderGains(float xf, int curve, float& gainA, float& gainB) const noexcept {
    switch (curve) {
        case 1:
            gainA = 1.0f - xf;
            gainB = xf;
            break;
        case 2:
            gainA = xf <= 0.90f ? 1.0f : (1.0f - xf) / 0.10f;
            gainB = xf >= 0.10f ? 1.0f : xf / 0.10f;
            break;
        case 0:
        default:
            gainA = std::cos(xf * kPiHalf);
            gainB = std::sin(xf * kPiHalf);
            break;
    }
}

void AudioEngine::updateSyncCoordinator() noexcept {
    const int masterIdx = masterDeck_.load(std::memory_order_relaxed);
    const int slaveIdx = 1 - masterIdx;
    const DeckEngine& master = deck(masterIdx);
    DeckEngine& slave = deck(slaveIdx);

    if (!deckSynced_[slaveIdx].load(std::memory_order_relaxed)) {
        return;
    }
    const double mBpm = master.baseBpm();
    const double sBpm = slave.baseBpm();
    if (mBpm <= 0.0 || sBpm <= 0.0) {
        return;
    }
    const double mEffBpm = mBpm * static_cast<double>(master.effectiveRatio());
    double ratio = mEffBpm / sBpm;
    const double candidates[3] = {ratio * 0.5, ratio, ratio * 2.0};
    double bestRatio = ratio;
    double bestLog = std::fabs(std::log2(std::max(0.01, ratio)));
    for (double c : candidates) {
        const double l = std::fabs(std::log2(std::max(0.01, c)));
        if (l < bestLog) {
            bestLog = l;
            bestRatio = c;
        }
    }
    bestRatio = std::clamp(bestRatio, 0.5, 1.5);

    float microNudge = 0.0f;
    if (syncMode_.load(std::memory_order_relaxed) == 1 && master.isPlaying() && slave.isPlaying()) {
        const double mFramesPerBeat = (60.0 / mBpm) * static_cast<double>(kCanonicalSampleRate);
        const double sFramesPerBeat = (60.0 / sBpm) * static_cast<double>(kCanonicalSampleRate);
        const double mBeats = (static_cast<double>(master.playheadFrame()) - static_cast<double>(master.downbeatFrame())) / mFramesPerBeat;
        const double sBeats = (static_cast<double>(slave.playheadFrame()) - static_cast<double>(slave.downbeatFrame())) / sFramesPerBeat;
        double mPhase = mBeats - std::floor(mBeats);
        double sPhase = sBeats - std::floor(sBeats);
        double err = mPhase - sPhase;
        if (err > 0.5) err -= 1.0;
        if (err < -0.5) err += 1.0;
        microNudge = static_cast<float>(std::clamp(err * 0.08, -0.005, 0.005));
    }

    slave.setSyncMicroNudge(static_cast<float>(bestRatio), true, microNudge);
}

oboe::DataCallbackResult AudioEngine::onAudioReady(
    oboe::AudioStream* /*audioStream*/,
    void* audioData,
    int32_t numFrames) {
    auto* out = static_cast<float*>(audioData);

    // Step real-time AutoMix automation state machine (zero-alloc, zero-lock)
    const AutoMixSpec peekSpec = autoMix_.currentSpecSnapshot();
    const int peekOutIdx = peekSpec.outDeck == 1 ? 1 : 0;
    DeckEngine& peekOutDeck = deck(peekOutIdx);
    const AutoMixStepResult amStep = autoMix_.step(
        numFrames,
        static_cast<double>(kCanonicalSampleRate),
        peekOutDeck.isPlaying(),
        peekOutDeck.playheadFrame(),
        static_cast<double>(peekOutDeck.effectiveBpm())
    );

    if (amStep.justStarted) {
        const AutoMixSpec& s = amStep.activeSpec;
        DeckEngine& outD = deck(s.outDeck);
        DeckEngine& inD = deck(s.inDeck);
        if (s.recipe != static_cast<int32_t>(AutoMixRecipeId::ECHO_OUT)) {
            inD.rtSeekToFrame(s.inStartFrame);
            inD.rtPlay();
            masterDeck_.store(s.outDeck, std::memory_order_relaxed);
            syncMode_.store(1, std::memory_order_relaxed);
            deckSynced_[s.outDeck].store(false, std::memory_order_relaxed);
            deckSynced_[s.inDeck].store(true, std::memory_order_relaxed);
        } else {
            deckSynced_[s.inDeck].store(false, std::memory_order_relaxed);
        }
        if (s.useOutLoopRescue && s.outLoopEndFrame > s.outLoopStartFrame) {
            outD.rtSetLoop(s.outLoopStartFrame, s.outLoopEndFrame);
        }
        inD.setPitchSemiTones(s.inPitchSemiTones);
        autoGainTrim_[s.inDeck].store(std::clamp(s.inGainTrim, 0.50f, 1.50f), std::memory_order_relaxed);
        if (s.useStemsOut) {
            outD.resetStemsNeutral();
            if (outD.hasUserFullStems()) outD.setStemsActive(true);
        }
        if (s.useStemsIn) {
            inD.resetStemsNeutral();
            if (inD.hasUserFullStems()) inD.setStemsActive(true);
        }
    }

    if (amStep.isRunning) {
        const AutoMixSpec& s = amStep.activeSpec;
        const AutoMixFrameTargets& t = amStep.targets;
        DeckEngine& outD = deck(s.outDeck);
        DeckEngine& inD = deck(s.inDeck);

        if (t.triggerEchoInDeck) {
            inD.rtSeekToFrame(s.inStartFrame);
            inD.rtPlay();
            deckSynced_[s.inDeck].store(false, std::memory_order_relaxed);
        }

        crossfader_.store(t.crossfader, std::memory_order_relaxed);
        eqLow_[s.outDeck].store(t.outEqLow, std::memory_order_relaxed);
        eqMid_[s.outDeck].store(t.outEqMid, std::memory_order_relaxed);
        eqHigh_[s.outDeck].store(t.outEqHigh, std::memory_order_relaxed);
        eqKillMask_[s.outDeck].store(t.outLowKill ? 1u : 0u, std::memory_order_relaxed);
        eqLow_[s.inDeck].store(t.inEqLow, std::memory_order_relaxed);
        eqMid_[s.inDeck].store(t.inEqMid, std::memory_order_relaxed);
        eqHigh_[s.inDeck].store(t.inEqHigh, std::memory_order_relaxed);
        eqKillMask_[s.inDeck].store(t.inLowKill ? 1u : 0u, std::memory_order_relaxed);
        filterVal_[s.outDeck].store(t.outFilter, std::memory_order_relaxed);
        filterVal_[s.inDeck].store(t.inFilter, std::memory_order_relaxed);

        if (t.outEchoEnabled) {
            const float xFb = std::clamp((t.outEchoFeedback - 0.25f) / 0.58f, 0.0f, 1.0f);
            fxType_[s.outDeck].store(1, std::memory_order_relaxed);
            fxEnabled_[s.outDeck].store(true, std::memory_order_relaxed);
            fxX_[s.outDeck].store(xFb, std::memory_order_relaxed);
            fxY_[s.outDeck].store(t.outEchoWet, std::memory_order_relaxed);
            fxBeatDiv_[s.outDeck].store(t.outEchoBeatDiv, std::memory_order_relaxed);
            fxTargetMaster_[s.outDeck].store(false, std::memory_order_relaxed);
        } else if (s.recipe == static_cast<int32_t>(AutoMixRecipeId::ECHO_OUT) ||
                   s.recipe == static_cast<int32_t>(AutoMixRecipeId::STEM_DRUM_BRIDGE)) {
            fxEnabled_[s.outDeck].store(false, std::memory_order_relaxed);
            fxY_[s.outDeck].store(0.0f, std::memory_order_relaxed);
        }

        if (t.updateOutStems) {
            for (int i = 0; i < 4; ++i) outD.setStemGain(i, t.outStemGains[i]);
        }
        if (t.updateInStems) {
            for (int i = 0; i < 4; ++i) inD.setStemGain(i, t.inStemGains[i]);
        }
        if (t.applyOutTempoRamp) {
            outD.setAutoTempoOverride(true, t.outTempoRatio);
        }
    }

    if (amStep.justCompleted) {
        const AutoMixSpec& s = amStep.activeSpec;
        DeckEngine& outD = deck(s.outDeck);
        DeckEngine& inD = deck(s.inDeck);
        outD.rtPause();
        outD.rtClearLoop();
        outD.setAutoTempoOverride(false, 1.0f);
        outD.resetStemsNeutral();
        outD.rtClearWindowedStemsIfInternal();

        eqLow_[s.outDeck].store(0.5f, std::memory_order_relaxed);
        eqMid_[s.outDeck].store(0.5f, std::memory_order_relaxed);
        eqHigh_[s.outDeck].store(0.5f, std::memory_order_relaxed);
        eqKillMask_[s.outDeck].store(0u, std::memory_order_relaxed);
        filterVal_[s.outDeck].store(0.5f, std::memory_order_relaxed);
        fxType_[s.outDeck].store(0, std::memory_order_relaxed);
        fxEnabled_[s.outDeck].store(false, std::memory_order_relaxed);
        fxY_[s.outDeck].store(0.0f, std::memory_order_relaxed);

        eqLow_[s.inDeck].store(0.5f, std::memory_order_relaxed);
        eqMid_[s.inDeck].store(0.5f, std::memory_order_relaxed);
        eqHigh_[s.inDeck].store(0.5f, std::memory_order_relaxed);
        eqKillMask_[s.inDeck].store(0u, std::memory_order_relaxed);
        filterVal_[s.inDeck].store(0.5f, std::memory_order_relaxed);
        inD.resetStemsNeutral();
        inD.rtClearWindowedStemsIfInternal();
        inD.setAutoTempoOverride(false, 1.0f);
        inD.setTempoSlider(0.0f);

        masterDeck_.store(s.inDeck, std::memory_order_relaxed);
        deckSynced_[s.inDeck].store(false, std::memory_order_relaxed);
        deckSynced_[s.outDeck].store(false, std::memory_order_relaxed);
        crossfader_.store(s.inDeck == 0 ? 0.0f : 1.0f, std::memory_order_relaxed);
        // Retain autoGainTrim_[s.inDeck] and inD's pitchSemiTones until next track load
    }

    const float xf = crossfader_.load(std::memory_order_relaxed);
    // Force equal-power SMOOTH curve internally during active AutoMix so SHARP_CUT never slams +3 dB
    const int curve = amStep.isRunning ? 0 : crossfaderCurve_.load(std::memory_order_relaxed);
    float xfGainA = 1.0f, xfGainB = 1.0f;
    computeCrossfaderGains(xf, curve, xfGainA, xfGainB);

    const float targetTrimA = autoGainTrim_[0].load(std::memory_order_relaxed);
    const float targetTrimB = autoGainTrim_[1].load(std::memory_order_relaxed);
    const float volABase = channelVol_[0].load(std::memory_order_relaxed);
    const float volBBase = channelVol_[1].load(std::memory_order_relaxed);
    constexpr float kTrimSmoothAlpha = 0.001133f; // ~20 ms 1-pole @ 44.1 kHz

    const uint32_t kMaskA = eqKillMask_[0].load(std::memory_order_relaxed);
    const uint32_t kMaskB = eqKillMask_[1].load(std::memory_order_relaxed);
    const float eqAL = LinkwitzRileyEq3::knobToGain(eqLow_[0].load(std::memory_order_relaxed), (kMaskA & 1u) != 0);
    const float eqAM = LinkwitzRileyEq3::knobToGain(eqMid_[0].load(std::memory_order_relaxed), (kMaskA & 2u) != 0);
    const float eqAH = LinkwitzRileyEq3::knobToGain(eqHigh_[0].load(std::memory_order_relaxed), (kMaskA & 4u) != 0);
    const float eqBL = LinkwitzRileyEq3::knobToGain(eqLow_[1].load(std::memory_order_relaxed), (kMaskB & 1u) != 0);
    const float eqBM = LinkwitzRileyEq3::knobToGain(eqMid_[1].load(std::memory_order_relaxed), (kMaskB & 2u) != 0);
    const float eqBH = LinkwitzRileyEq3::knobToGain(eqHigh_[1].load(std::memory_order_relaxed), (kMaskB & 4u) != 0);

    const float fltA = filterVal_[0].load(std::memory_order_relaxed);
    const float fltB = filterVal_[1].load(std::memory_order_relaxed);

    const int fxTypeA = fxType_[0].load(std::memory_order_relaxed);
    const int fxTypeB = fxType_[1].load(std::memory_order_relaxed);
    const bool fxEnA = fxEnabled_[0].load(std::memory_order_relaxed);
    const bool fxEnB = fxEnabled_[1].load(std::memory_order_relaxed);
    const float fxXA = fxX_[0].load(std::memory_order_relaxed);
    const float fxXB = fxX_[1].load(std::memory_order_relaxed);
    const float fxYA = fxY_[0].load(std::memory_order_relaxed);
    const float fxYB = fxY_[1].load(std::memory_order_relaxed);
    const float fxDivA = fxBeatDiv_[0].load(std::memory_order_relaxed);
    const float fxDivB = fxBeatDiv_[1].load(std::memory_order_relaxed);
    const bool fxMasterA = fxTargetMaster_[0].load(std::memory_order_relaxed);
    const bool fxMasterB = fxTargetMaster_[1].load(std::memory_order_relaxed);

    const float bpmA = deckA_.effectiveBpm() > 10.0f ? deckA_.effectiveBpm() : 120.0f;
    const float bpmB = deckB_.effectiveBpm() > 10.0f ? deckB_.effectiveBpm() : 120.0f;
    const bool isRec = recordingActive_.load(std::memory_order_relaxed);

    float peakAL = 0.0f, peakAR = 0.0f;
    float peakBL = 0.0f, peakBR = 0.0f;
    float peakML = 0.0f, peakMR = 0.0f;

    int32_t offset = 0;
    while (offset < numFrames) {
        const int32_t chunk = std::min(numFrames - offset, kMaxBlockFrames);
        deckA_.readAudio(deckABuf_, chunk);
        deckB_.readAudio(deckBBuf_, chunk);

        for (int32_t i = 0; i < chunk; ++i) {
            const int32_t idxL = i * 2;
            const int32_t idxR = idxL + 1;

            smoothedAutoTrim_[0] += (targetTrimA - smoothedAutoTrim_[0]) * kTrimSmoothAlpha;
            smoothedAutoTrim_[1] += (targetTrimB - smoothedAutoTrim_[1]) * kTrimSmoothAlpha;
            const float volA = volABase * smoothedAutoTrim_[0];
            const float volB = volBBase * smoothedAutoTrim_[1];

            // Deck A: EQ -> Filter -> Pre-fader FX -> Channel Vol -> Crossfader
            float aL, aR;
            eq_[0].process(deckABuf_[idxL], deckABuf_[idxR], eqAL, eqAM, eqAH, aL, aR);
            filter_[0].process(aL, aR, fltA, aL, aR);
            if (!fxMasterA) {
                fx_[0].processPreFader(fxTypeA, fxEnA, fxXA, fxYA, fxDivA, bpmA, aL, aR, aL, aR);
            }
            const float aPreFaderL = aL * volA * xfGainA;
            const float aPreFaderR = aR * volA * xfGainA;

            // Deck B: EQ -> Filter -> Pre-fader FX -> Channel Vol -> Crossfader
            float bL, bR;
            eq_[1].process(deckBBuf_[idxL], deckBBuf_[idxR], eqBL, eqBM, eqBH, bL, bR);
            filter_[1].process(bL, bR, fltB, bL, bR);
            if (!fxMasterB) {
                fx_[1].processPreFader(fxTypeB, fxEnB, fxXB, fxYB, fxDivB, bpmB, bL, bR, bL, bR);
            }
            const float bPreFaderL = bL * volB * xfGainB;
            const float bPreFaderR = bR * volB * xfGainB;

            peakAL = std::max(peakAL, std::fabs(aL * volA));
            peakAR = std::max(peakAR, std::fabs(aR * volA));
            peakBL = std::max(peakBL, std::fabs(bL * volB));
            peakBR = std::max(peakBR, std::fabs(bR * volB));

            float sumL = aPreFaderL + bPreFaderL;
            float sumR = aPreFaderR + bPreFaderR;

            // Post-fader FX wet returns (allows Echo & Reverb tails to ring out cleanly!)
            float wetAL = 0.0f, wetAR = 0.0f, wetBL = 0.0f, wetBR = 0.0f;
            if (!fxMasterA) {
                fx_[0].processPostFaderSend(fxTypeA, fxEnA, fxXA, fxYA, fxDivA, bpmA, aPreFaderL, aPreFaderR, wetAL, wetAR);
            } else {
                fx_[0].processPreFader(fxTypeA, fxEnA, fxXA, fxYA, fxDivA, bpmA, sumL, sumR, sumL, sumR);
                fx_[0].processPostFaderSend(fxTypeA, fxEnA, fxXA, fxYA, fxDivA, bpmA, sumL, sumR, wetAL, wetAR);
            }
            if (!fxMasterB) {
                fx_[1].processPostFaderSend(fxTypeB, fxEnB, fxXB, fxYB, fxDivB, bpmB, bPreFaderL, bPreFaderR, wetBL, wetBR);
            } else {
                fx_[1].processPreFader(fxTypeB, fxEnB, fxXB, fxYB, fxDivB, bpmB, sumL, sumR, sumL, sumR);
                fx_[1].processPostFaderSend(fxTypeB, fxEnB, fxXB, fxYB, fxDivB, bpmB, sumL, sumR, wetBL, wetBR);
            }

            // Soft-knee tanh master limiter prevents harsh digital clipping
            const float mL = std::tanh(sumL + wetAL + wetBL);
            const float mR = std::tanh(sumR + wetAR + wetBR);

            const int32_t outIdx = (offset + i) * 2;
            out[outIdx] = mL;
            out[outIdx + 1] = mR;

            if (isRec) {
                recordScratch_[idxL] = floatToPcm16(mL);
                recordScratch_[idxR] = floatToPcm16(mR);
            }

            peakML = std::max(peakML, std::fabs(mL));
            peakMR = std::max(peakMR, std::fabs(mR));
        }

        if (isRec) {
            const size_t wrote = recordRing_.write(recordScratch_, static_cast<size_t>(chunk) * kChannels);
            recordingFrames_.fetch_add(static_cast<int64_t>(wrote / kChannels), std::memory_order_relaxed);
        }

        offset += chunk;
    }

    deckA_.setVuLevels(peakAL, peakAR);
    deckB_.setVuLevels(peakBL, peakBR);
    masterVuLeft_.store(peakML, std::memory_order_relaxed);
    masterVuRight_.store(peakMR, std::memory_order_relaxed);

    updateSyncCoordinator();
    return oboe::DataCallbackResult::Continue;
}

void AudioEngine::fillTelemetry(double* outArray, int length) const noexcept {
    if (length < 37) return;
    const DeckTelemetrySnapshot a = deckA_.snapshotTelemetry();
    const DeckTelemetrySnapshot b = deckB_.snapshotTelemetry();

    auto packDeck = [&](int base, const DeckTelemetrySnapshot& s) {
        outArray[base + 0] = static_cast<double>(s.playheadFrame);
        outArray[base + 1] = static_cast<double>(s.totalFrames);
        outArray[base + 2] = static_cast<double>(s.cueFrame);
        outArray[base + 3] = s.isPlaying ? 1.0 : 0.0;
        outArray[base + 4] = s.stemsActive ? 1.0 : 0.0;
        outArray[base + 5] = s.loopActive ? 1.0 : 0.0;
        outArray[base + 6] = static_cast<double>(s.loopStartFrame);
        outArray[base + 7] = static_cast<double>(s.loopEndFrame);
        outArray[base + 8] = static_cast<double>(s.effectiveRatio);
        outArray[base + 9] = static_cast<double>(s.effectiveBpm);
        outArray[base + 10] = static_cast<double>(s.beatPhase);
        outArray[base + 11] = static_cast<double>(s.barBeatIndex);
    };

    packDeck(0, a);
    packDeck(12, b);

    outArray[24] = static_cast<double>(masterVuLeft_.load(std::memory_order_relaxed));
    outArray[25] = static_cast<double>(masterVuRight_.load(std::memory_order_relaxed));
    outArray[26] = static_cast<double>(a.vuLeft);
    outArray[27] = static_cast<double>(b.vuLeft);
    outArray[28] = static_cast<double>(recordingFrames_.load(std::memory_order_relaxed));

    const AutoMixSpec spec = autoMix_.currentSpecSnapshot();
    const int outIdx = spec.outDeck == 1 ? 1 : 0;
    const int inIdx = 1 - outIdx;
    outArray[29] = static_cast<double>(autoMix_.state());
    outArray[30] = static_cast<double>(autoMix_.progress());
    outArray[31] = static_cast<double>(crossfader_.load(std::memory_order_relaxed));
    outArray[32] = static_cast<double>(eqLow_[outIdx].load(std::memory_order_relaxed));
    outArray[33] = static_cast<double>(eqLow_[inIdx].load(std::memory_order_relaxed));
    outArray[34] = static_cast<double>(filterVal_[outIdx].load(std::memory_order_relaxed));
    outArray[35] = static_cast<double>(filterVal_[inIdx].load(std::memory_order_relaxed));
    outArray[36] = static_cast<double>(fxY_[outIdx].load(std::memory_order_relaxed));
}

} // namespace mixdeck
