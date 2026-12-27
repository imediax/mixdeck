#include "deck_engine.h"

#include <algorithm>
#include <android/log.h>
#include <chrono>
#include <cmath>
#include <cstring>
#include <sys/resource.h>

namespace mixdeck {

namespace {
constexpr const char* kTag = "MixDeckDeck";

float clampRatio(float r) noexcept {
    return std::clamp(r, 0.50f, 1.50f);
}

} // namespace

DeckEngine::DeckEngine(int deckIndex) : deckIndex_(deckIndex) {
    soundTouch_.setSampleRate(static_cast<uint>(kCanonicalSampleRate));
    soundTouch_.setChannels(static_cast<uint>(kChannels));
    // Tuned for music & vocals (high fidelity, clean transients, natural formants)
    soundTouch_.setSetting(SETTING_USE_AA_FILTER, 1);
    soundTouch_.setSetting(SETTING_USE_QUICKSEEK, 0);
    soundTouch_.setSetting(SETTING_SEQUENCE_MS, 40);
    soundTouch_.setSetting(SETTING_SEEKWINDOW_MS, 15);
    soundTouch_.setSetting(SETTING_OVERLAP_MS, 8);
    soundTouch_.setTempo(1.0);
    soundTouch_.setPitch(1.0);
    soundTouch_.setRate(1.0);
}

DeckEngine::~DeckEngine() {
    stopFeeder();
    delete activeSource_;
    activeSource_ = nullptr;
    delete pendingSource_.exchange(nullptr);
    delete retiredSource_.exchange(nullptr);
    delete activeStems_;
    activeStems_ = nullptr;
    delete pendingStems_.exchange(nullptr);
    delete retiredStems_.exchange(nullptr);
}

void DeckEngine::startFeeder() {
    if (running_.exchange(true)) return;
    feederThread_ = std::thread(&DeckEngine::feederLoop, this);
}

void DeckEngine::stopFeeder() {
    if (!running_.exchange(false)) return;
    if (feederThread_.joinable()) {
        feederThread_.join();
    }
}

void DeckEngine::reclaimRetiredSources() {
    delete retiredSource_.exchange(nullptr, std::memory_order_acq_rel);
    delete retiredStems_.exchange(nullptr, std::memory_order_acq_rel);
}

bool DeckEngine::loadTrackPcm(const std::string& pcmPath) {
    reclaimRetiredSources();
    auto newSource = PcmMmapSource::openRawPcm(pcmPath);
    if (!newSource) {
        return false;
    }
    const int64_t frames = newSource->totalFrames();
    PcmMmapSource* rawPtr = newSource.release();
    PcmMmapSource* prevPending = pendingSource_.exchange(rawPtr, std::memory_order_acq_rel);
    delete prevPending;

    // Clear any previously loaded stems when loading a new track
    delete pendingStems_.exchange(nullptr, std::memory_order_acq_rel);
    hasStemsLoaded_.store(false, std::memory_order_release);
    stemsActive_.store(false, std::memory_order_release);

    totalFrames_.store(frames, std::memory_order_release);
    playheadFrame_.store(0, std::memory_order_release);
    cueFrame_.store(0, std::memory_order_release);
    isPlaying_.store(false, std::memory_order_release);
    loopActiveAtomic_.store(false, std::memory_order_release);

    commandQueue_.push(DeckCommand{DeckCommandType::SWAP_SOURCE, 0, 0, 0, 0.0f});
    commandQueue_.push(DeckCommand{DeckCommandType::CLEAR_STEMS, 0, 0, 0, 0.0f});
    __android_log_print(ANDROID_LOG_INFO, kTag, "Deck %d loaded PCM (%lld frames)", deckIndex_, static_cast<long long>(frames));
    return true;
}

bool DeckEngine::hotSwapStems(const std::array<std::string, 4>& wavPaths) {
    reclaimRetiredSources();
    const int64_t expectedFrames = totalFrames_.load(std::memory_order_acquire);
    if (expectedFrames <= 0) {
        return false;
    }
    auto newSet = StemMmapSet::open(wavPaths);
    if (!newSet || newSet->totalFrames != expectedFrames) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "Deck %d stem hot-swap rejected: frame mismatch", deckIndex_);
        return false;
    }
    StemMmapSet* rawPtr = newSet.release();
    StemMmapSet* prevPending = pendingStems_.exchange(rawPtr, std::memory_order_acq_rel);
    delete prevPending;

    hasStemsLoaded_.store(true, std::memory_order_release);
    stemsActive_.store(true, std::memory_order_release);
    commandQueue_.push(DeckCommand{DeckCommandType::SWAP_STEMS, 0, 0, 0, 0.0f});
    __android_log_print(ANDROID_LOG_INFO, kTag, "Deck %d queued stem hot-swap (%lld frames)", deckIndex_, static_cast<long long>(expectedFrames));
    return true;
}

void DeckEngine::clearStems() {
    reclaimRetiredSources();
    hasStemsLoaded_.store(false, std::memory_order_release);
    stemsActive_.store(false, std::memory_order_release);
    commandQueue_.push(DeckCommand{DeckCommandType::CLEAR_STEMS, 0, 0, 0, 0.0f});
}

void DeckEngine::play() {
    commandQueue_.push(DeckCommand{DeckCommandType::PLAY});
}

void DeckEngine::pause() {
    commandQueue_.push(DeckCommand{DeckCommandType::PAUSE});
}

void DeckEngine::seekToFrame(int64_t frame, bool /*quantizeIfGrid*/) {
    const int64_t total = totalFrames_.load(std::memory_order_acquire);
    const int64_t clamped = std::clamp<int64_t>(frame, 0, std::max<int64_t>(0, total - 1));
    playheadFrame_.store(clamped, std::memory_order_release);
    commandQueue_.push(DeckCommand{DeckCommandType::SEEK, clamped});
}

void DeckEngine::setCueFrame(int64_t frame) {
    const int64_t total = totalFrames_.load(std::memory_order_acquire);
    const int64_t clamped = std::clamp<int64_t>(frame, 0, std::max<int64_t>(0, total - 1));
    cueFrame_.store(clamped, std::memory_order_release);
}

void DeckEngine::setCuePreview(bool holding) {
    cueHolding_.store(holding, std::memory_order_release);
    commandQueue_.push(DeckCommand{DeckCommandType::SET_CUE_HOLD, cueFrame_.load(std::memory_order_acquire), 0, holding ? 1 : 0});
}

void DeckEngine::setTempoSlider(float sliderNormalized) {
    const float clamped = std::clamp(sliderNormalized, -1.0f, 1.0f);
    tempoSlider_.store(clamped, std::memory_order_release);
    if (!syncActive_.load(std::memory_order_relaxed)) {
        const float r = clampRatio(1.0f + clamped * pitchRange_.load(std::memory_order_relaxed) + pitchBendNudge_.load(std::memory_order_relaxed));
        effectiveRatio_.store(r, std::memory_order_release);
    }
}

void DeckEngine::setPitchRange(float percent) {
    const float clamped = std::clamp(percent, 0.01f, 0.50f);
    pitchRange_.store(clamped, std::memory_order_release);
    if (!syncActive_.load(std::memory_order_relaxed)) {
        const float r = clampRatio(1.0f + tempoSlider_.load(std::memory_order_relaxed) * clamped + pitchBendNudge_.load(std::memory_order_relaxed));
        effectiveRatio_.store(r, std::memory_order_release);
    }
}

void DeckEngine::setKeyLock(bool enabled) {
    keyLock_.store(enabled, std::memory_order_release);
}

void DeckEngine::setBeatGrid(double bpm, int64_t downbeatFrame) {
    baseBpm_.store(bpm > 0.0 ? bpm : 0.0, std::memory_order_release);
    downbeatFrame_.store(std::max<int64_t>(0, downbeatFrame), std::memory_order_release);
}

void DeckEngine::setSyncParams(bool synced, float externalTargetRatio) {
    syncActive_.store(synced, std::memory_order_release);
    syncRatioOverride_.store(clampRatio(externalTargetRatio), std::memory_order_release);
}

void DeckEngine::setSyncMicroNudge(float ratioOverride, bool active, float nudgeDelta) {
    syncActive_.store(active, std::memory_order_release);
    if (active) {
        syncRatioOverride_.store(clampRatio(ratioOverride), std::memory_order_release);
        syncMicroNudge_.store(std::clamp(nudgeDelta, -0.005f, 0.005f), std::memory_order_release);
    } else {
        syncMicroNudge_.store(0.0f, std::memory_order_release);
    }
}

void DeckEngine::setPitchBendNudge(float nudgeRatio) {
    pitchBendNudge_.store(std::clamp(nudgeRatio, -0.10f, 0.10f), std::memory_order_release);
}

void DeckEngine::setScratchState(bool touching, float velocityRatio) {
    scratchTouching_.store(touching, std::memory_order_release);
    scratchVelocity_.store(std::clamp(velocityRatio, -8.0f, 8.0f), std::memory_order_release);
}

void DeckEngine::setStemGain(int stemIndex, float gain) {
    if (stemIndex < 0 || stemIndex >= 4) return;
    stemGains_[stemIndex].store(std::clamp(gain, 0.0f, 1.5f), std::memory_order_release);
}

void DeckEngine::setStemMuted(int stemIndex, bool muted) {
    if (stemIndex < 0 || stemIndex >= 4) return;
    const uint32_t bit = 1u << static_cast<uint32_t>(stemIndex);
    if (muted) {
        stemMutedMask_.fetch_or(bit, std::memory_order_acq_rel);
    } else {
        stemMutedMask_.fetch_and(~bit, std::memory_order_acq_rel);
    }
}

void DeckEngine::setStemSolo(int stemIndex, bool solo) {
    if (stemIndex < 0 || stemIndex >= 4) return;
    const uint32_t bit = 1u << static_cast<uint32_t>(stemIndex);
    if (solo) {
        stemSoloMask_.fetch_or(bit, std::memory_order_acq_rel);
    } else {
        stemSoloMask_.fetch_and(~bit, std::memory_order_acq_rel);
    }
}

void DeckEngine::setStemsActive(bool active) {
    if (active && !hasStemsLoaded_.load(std::memory_order_acquire)) return;
    stemsActive_.store(active, std::memory_order_release);
}

void DeckEngine::setLoop(int64_t startFrame, int64_t endFrame, float /*bars*/) {
    if (endFrame <= startFrame) return;
    commandQueue_.push(DeckCommand{DeckCommandType::SET_LOOP, startFrame, endFrame, 1, 0.0f});
}

void DeckEngine::clearLoop() {
    commandQueue_.push(DeckCommand{DeckCommandType::CLEAR_LOOP});
}

void DeckEngine::requestOutputFlush() {
    if (!streamActive_.load(std::memory_order_acquire)) {
        audioRing_.clearUnsafe();
        flushPending_.store(false, std::memory_order_release);
        return;
    }
    flushPending_.store(true, std::memory_order_release);
    // Wait briefly (non-RT feeder thread only) for Oboe callback to acknowledge wait-free flush
    for (int i = 0; i < 20; ++i) {
        if (!flushPending_.load(std::memory_order_acquire)) return;
        if (!streamActive_.load(std::memory_order_acquire)) {
            audioRing_.clearUnsafe();
            flushPending_.store(false, std::memory_order_release);
            return;
        }
        std::this_thread::sleep_for(std::chrono::milliseconds(1));
    }
}

void DeckEngine::applySoundTouchParams(float ratio, bool keyLock) {
    if (keyLock != lastKeyLock_ || std::fabs(ratio - lastAppliedRatio_) > 0.0002f) {
        if (keyLock) {
            soundTouch_.setRate(1.0);
            soundTouch_.setPitch(1.0);
            soundTouch_.setTempo(ratio);
        } else {
            soundTouch_.setTempo(1.0);
            soundTouch_.setPitch(1.0);
            soundTouch_.setRate(ratio);
        }
        lastKeyLock_ = keyLock;
        lastAppliedRatio_ = ratio;
    }
}

void DeckEngine::readSourceStereoFrame(int64_t frameIdx, float& outL, float& outR, bool useStems) noexcept {
    if (useStems && activeStems_ != nullptr) {
        float gains[4];
        for (int i = 0; i < 4; ++i) gains[i] = stemGains_[i].load(std::memory_order_relaxed);
        activeStems_->readMixedFrame(
            frameIdx,
            gains,
            stemMutedMask_.load(std::memory_order_relaxed),
            stemSoloMask_.load(std::memory_order_relaxed),
            outL,
            outR
        );
    } else if (activeSource_ != nullptr) {
        activeSource_->readFrame(frameIdx, outL, outR);
    } else {
        outL = 0.0f;
        outR = 0.0f;
    }
}

void DeckEngine::readSourceInterpolated(double framePos, float& outL, float& outR, bool useStems) noexcept {
    if (useStems && activeStems_ != nullptr) {
        float gains[4];
        for (int i = 0; i < 4; ++i) gains[i] = stemGains_[i].load(std::memory_order_relaxed);
        activeStems_->readMixedInterpolated(
            framePos,
            gains,
            stemMutedMask_.load(std::memory_order_relaxed),
            stemSoloMask_.load(std::memory_order_relaxed),
            outL,
            outR
        );
    } else if (activeSource_ != nullptr) {
        activeSource_->readInterpolated(framePos, outL, outR);
    } else {
        outL = 0.0f;
        outR = 0.0f;
    }
}

void DeckEngine::processCommands() {
    DeckCommand cmd;
    while (commandQueue_.pop(cmd)) {
        switch (cmd.type) {
            case DeckCommandType::SWAP_SOURCE: {
                PcmMmapSource* next = pendingSource_.exchange(nullptr, std::memory_order_acq_rel);
                if (next != nullptr) {
                    PcmMmapSource* old = activeSource_;
                    activeSource_ = next;
                    if (old != nullptr) {
                        delete retiredSource_.exchange(old, std::memory_order_acq_rel);
                    }
                    feederPos_ = 0.0;
                    feederPlaying_ = false;
                    loopActive_ = false;
                    soundTouch_.clear();
                    requestOutputFlush();
                    isPlaying_.store(false, std::memory_order_release);
                    playheadFrame_.store(0, std::memory_order_release);
                }
                break;
            }
            case DeckCommandType::SWAP_STEMS: {
                StemMmapSet* next = pendingStems_.exchange(nullptr, std::memory_order_acq_rel);
                if (next != nullptr) {
                    StemMmapSet* old = activeStems_;
                    activeStems_ = next;
                    if (old != nullptr) {
                        delete retiredStems_.exchange(old, std::memory_order_acq_rel);
                    }
                    stemCrossfadeTargetUseStems_ = true;
                    stemCrossfadeRemaining_ = kCrossfadeFrames;
                }
                break;
            }
            case DeckCommandType::CLEAR_STEMS: {
                if (activeStems_ != nullptr) {
                    StemMmapSet* old = activeStems_;
                    activeStems_ = nullptr;
                    delete retiredStems_.exchange(old, std::memory_order_acq_rel);
                }
                stemCrossfadeTargetUseStems_ = false;
                stemCrossfadeRemaining_ = 0;
                break;
            }
            case DeckCommandType::PLAY: {
                if (activeSource_ != nullptr) {
                    if (feederPos_ >= static_cast<double>(activeSource_->totalFrames())) {
                        feederPos_ = 0.0;
                    }
                    feederPlaying_ = true;
                    isPlaying_.store(true, std::memory_order_release);
                }
                break;
            }
            case DeckCommandType::PAUSE: {
                feederPlaying_ = false;
                isPlaying_.store(false, std::memory_order_release);
                soundTouch_.clear();
                requestOutputFlush();
                break;
            }
            case DeckCommandType::SEEK: {
                if (activeSource_ != nullptr) {
                    const double target = static_cast<double>(
                        std::clamp<int64_t>(cmd.frameArg, 0, std::max<int64_t>(0, activeSource_->totalFrames() - 1))
                    );
                    if (feederPlaying_) {
                        // Brief clickless crossfade fade-in from new seek position
                        readSourceStereoFrame(static_cast<int64_t>(feederPos_), seekFadeOutL_, seekFadeOutR_,
                                              activeStems_ != nullptr && stemsActive_.load(std::memory_order_relaxed));
                        seekCrossfadeRemaining_ = kCrossfadeFrames;
                    }
                    feederPos_ = target;
                    soundTouch_.clear();
                    requestOutputFlush();
                    playheadFrame_.store(static_cast<int64_t>(target), std::memory_order_release);
                }
                break;
            }
            case DeckCommandType::SET_CUE_HOLD: {
                if (activeSource_ != nullptr) {
                    const int64_t cuePos = std::clamp<int64_t>(cmd.frameArg, 0, std::max<int64_t>(0, activeSource_->totalFrames() - 1));
                    feederPos_ = static_cast<double>(cuePos);
                    soundTouch_.clear();
                    requestOutputFlush();
                    if (cmd.intArg != 0) {
                        feederPlaying_ = true;
                        isPlaying_.store(true, std::memory_order_release);
                    } else {
                        feederPlaying_ = false;
                        isPlaying_.store(false, std::memory_order_release);
                    }
                    playheadFrame_.store(cuePos, std::memory_order_release);
                }
                break;
            }
            case DeckCommandType::SET_LOOP: {
                if (activeSource_ != nullptr && cmd.frameArg2 > cmd.frameArg) {
                    loopStart_ = std::max<int64_t>(0, cmd.frameArg);
                    loopEnd_ = std::min<int64_t>(activeSource_->totalFrames(), cmd.frameArg2);
                    loopActive_ = (loopEnd_ - loopStart_) >= kLoopFadeFrames * 2;
                    loopActiveAtomic_.store(loopActive_, std::memory_order_release);
                    loopStartAtomic_.store(loopStart_, std::memory_order_release);
                    loopEndAtomic_.store(loopEnd_, std::memory_order_release);
                }
                break;
            }
            case DeckCommandType::CLEAR_LOOP: {
                loopActive_ = false;
                loopActiveAtomic_.store(false, std::memory_order_release);
                break;
            }
        }
    }
}

void DeckEngine::feederLoop() {
    setpriority(PRIO_PROCESS, 0, -16);
    while (running_.load(std::memory_order_acquire)) {
        processCommands();

        if (!activeSource_) {
            std::this_thread::sleep_for(std::chrono::milliseconds(5));
            continue;
        }

        const bool touchingScratch = scratchTouching_.load(std::memory_order_acquire);
        const bool shouldProduce = feederPlaying_ || touchingScratch || std::fabs(scratchInertia_) > 0.02f;

        if (!shouldProduce) {
            std::this_thread::sleep_for(std::chrono::milliseconds(3));
            continue;
        }

        const size_t queuedFrames = audioRing_.availableRead() / kChannels;
        if (queuedFrames >= kTargetFillFrames || flushPending_.load(std::memory_order_acquire)) {
            std::this_thread::sleep_for(std::chrono::milliseconds(1));
            continue;
        }

        produceChunk(feederPlaying_);
    }
}

void DeckEngine::produceChunk(bool wasPlaying) {
    const int64_t total = activeSource_->totalFrames();
    const bool useStemsTarget = (activeStems_ != nullptr) && stemsActive_.load(std::memory_order_acquire);
    const bool touchingScratch = scratchTouching_.load(std::memory_order_acquire);

    // Scratch / inertia bypasses SoundTouch for instant forward/reverse vinyl physics
    if (touchingScratch || (!feederScratching_ ? false : std::fabs(scratchInertia_) > 0.02f)) {
        float vel = touchingScratch ? scratchVelocity_.load(std::memory_order_acquire) : scratchInertia_;
        if (!feederScratching_) {
            feederScratching_ = true;
            soundTouch_.clear();
        }
        if (!touchingScratch) {
            scratchInertia_ *= 0.85f;
        } else {
            scratchInertia_ = vel;
        }
        const size_t chunk = std::min<size_t>(256, audioRing_.availableWrite() / kChannels);
        if (chunk == 0) return;

        for (size_t i = 0; i < chunk; ++i) {
            float l = 0.0f, r = 0.0f;
            readSourceInterpolated(feederPos_, l, r, useStemsTarget);
            rawBuffer_[i * 2] = l;
            rawBuffer_[i * 2 + 1] = r;
            feederPos_ = std::clamp(feederPos_ + static_cast<double>(vel), 0.0, static_cast<double>(std::max<int64_t>(0, total - 1)));
        }
        audioRing_.write(rawBuffer_, chunk * kChannels);
        playheadFrame_.store(static_cast<int64_t>(feederPos_), std::memory_order_release);
        effectiveRatio_.store(vel, std::memory_order_release);
        return;
    }

    if (feederScratching_) {
        feederScratching_ = false;
        scratchInertia_ = 0.0f;
        soundTouch_.clear();
    }

    // Compute effective tempo ratio
    float baseRatio;
    if (syncActive_.load(std::memory_order_acquire)) {
        baseRatio = syncRatioOverride_.load(std::memory_order_acquire) + syncMicroNudge_.load(std::memory_order_acquire);
    } else {
        baseRatio = 1.0f + tempoSlider_.load(std::memory_order_acquire) * pitchRange_.load(std::memory_order_acquire);
    }
    const float ratio = clampRatio(baseRatio + pitchBendNudge_.load(std::memory_order_acquire));
    const bool keyLock = keyLock_.load(std::memory_order_acquire);
    effectiveRatio_.store(ratio, std::memory_order_release);
    applySoundTouchParams(ratio, keyLock);

    // Fill raw PCM chunk (supporting seamless auto-loop wrap & stem hot-swap crossfade)
    int64_t intPos = static_cast<int64_t>(std::floor(feederPos_));
    size_t producedRaw = 0;
    for (size_t i = 0; i < kFeedChunkFrames; ++i) {
        if (loopActive_ && intPos >= loopEnd_) {
            intPos = loopStart_;
        }
        if (intPos >= total) {
            // Reached end of track
            feederPlaying_ = false;
            isPlaying_.store(false, std::memory_order_release);
            break;
        }

        float l = 0.0f, r = 0.0f;
        if (stemCrossfadeRemaining_ > 0 && activeStems_ != nullptr) {
            float fullL = 0.0f, fullR = 0.0f, stemL = 0.0f, stemR = 0.0f;
            readSourceStereoFrame(intPos, fullL, fullR, false);
            readSourceStereoFrame(intPos, stemL, stemR, true);
            const float alpha = 1.0f - static_cast<float>(stemCrossfadeRemaining_) / static_cast<float>(kCrossfadeFrames);
            const float wStem = stemCrossfadeTargetUseStems_ ? alpha : (1.0f - alpha);
            l = fullL * (1.0f - wStem) + stemL * wStem;
            r = fullR * (1.0f - wStem) + stemR * wStem;
            --stemCrossfadeRemaining_;
        } else {
            readSourceStereoFrame(intPos, l, r, useStemsTarget);
        }

        // Loop seam micro-crossfade near end of loop
        if (loopActive_) {
            const int64_t distToEnd = loopEnd_ - intPos;
            if (distToEnd > 0 && distToEnd <= kLoopFadeFrames) {
                const float fade = static_cast<float>(distToEnd) / static_cast<float>(kLoopFadeFrames);
                float startL = 0.0f, startR = 0.0f;
                readSourceStereoFrame(loopStart_ + (kLoopFadeFrames - distToEnd), startL, startR, useStemsTarget);
                l = l * fade + startL * (1.0f - fade);
                r = r * fade + startR * (1.0f - fade);
            }
        }

        // Seek jump micro-crossfade
        if (seekCrossfadeRemaining_ > 0) {
            const float alpha = 1.0f - static_cast<float>(seekCrossfadeRemaining_) / static_cast<float>(kCrossfadeFrames);
            l = seekFadeOutL_ * (1.0f - alpha) + l * alpha;
            r = seekFadeOutR_ * (1.0f - alpha) + r * alpha;
            --seekCrossfadeRemaining_;
        }

        rawBuffer_[i * 2] = l;
        rawBuffer_[i * 2 + 1] = r;
        ++intPos;
        ++producedRaw;
    }

    feederPos_ = static_cast<double>(intPos);

    if (producedRaw > 0) {
        soundTouch_.putSamples(rawBuffer_, static_cast<uint>(producedRaw));
    } else if (wasPlaying && !feederPlaying_) {
        soundTouch_.flush();
    }

    // Drain available stretched frames into lock-free ring buffer
    const size_t maxOutFrames = std::min<size_t>(kFeedChunkFrames * 3, audioRing_.availableWrite() / kChannels);
    if (maxOutFrames > 0) {
        const uint received = soundTouch_.receiveSamples(stretchedBuffer_, static_cast<uint>(maxOutFrames));
        if (received > 0) {
            audioRing_.write(stretchedBuffer_, static_cast<size_t>(received) * kChannels);
        }
    }

    // Compensate playhead for SoundTouch lookahead + queued ring buffer frames
    const double ringQueuedFrames = static_cast<double>(audioRing_.availableRead() / kChannels);
    const double stLatencyInputFrames =
        static_cast<double>(soundTouch_.numUnprocessedSamples()) +
        (static_cast<double>(soundTouch_.numSamples()) + ringQueuedFrames) * static_cast<double>(ratio);
    double audiblePos = feederPos_ - stLatencyInputFrames;
    if (loopActive_ && loopEnd_ > loopStart_) {
        const double loopLen = static_cast<double>(loopEnd_ - loopStart_);
        while (audiblePos < static_cast<double>(loopStart_)) {
            audiblePos += loopLen;
        }
    }
    const int64_t clampedAudible = std::clamp<int64_t>(static_cast<int64_t>(audiblePos), 0, std::max<int64_t>(0, total));
    playheadFrame_.store(clampedAudible, std::memory_order_release);
}

void DeckEngine::readAudio(float* interleavedOut, int32_t numFrames) noexcept {
    // Wait-free flush acknowledged strictly inside consumer callback
    if (flushPending_.load(std::memory_order_acquire)) {
        audioRing_.discardAllConsumer();
        flushPending_.store(false, std::memory_order_release);
        std::memset(interleavedOut, 0, static_cast<size_t>(numFrames) * kChannels * sizeof(float));
        return;
    }

    const size_t needFloats = static_cast<size_t>(numFrames) * kChannels;
    const size_t gotFloats = audioRing_.read(interleavedOut, needFloats);
    if (gotFloats < needFloats) {
        std::memset(interleavedOut + gotFloats, 0, (needFloats - gotFloats) * sizeof(float));
    }
}

DeckTelemetrySnapshot DeckEngine::snapshotTelemetry() const noexcept {
    DeckTelemetrySnapshot snap;
    snap.playheadFrame = playheadFrame_.load(std::memory_order_relaxed);
    snap.totalFrames = totalFrames_.load(std::memory_order_relaxed);
    snap.cueFrame = cueFrame_.load(std::memory_order_relaxed);
    snap.isPlaying = isPlaying_.load(std::memory_order_relaxed);
    snap.stemsActive = stemsActive_.load(std::memory_order_relaxed);
    snap.loopActive = loopActiveAtomic_.load(std::memory_order_relaxed);
    snap.loopStartFrame = loopStartAtomic_.load(std::memory_order_relaxed);
    snap.loopEndFrame = loopEndAtomic_.load(std::memory_order_relaxed);
    if (snap.isPlaying || scratchTouching_.load(std::memory_order_relaxed)) {
        snap.effectiveRatio = effectiveRatio_.load(std::memory_order_relaxed);
    } else {
        float currentRatio = syncActive_.load(std::memory_order_relaxed)
            ? (syncRatioOverride_.load(std::memory_order_relaxed) + syncMicroNudge_.load(std::memory_order_relaxed))
            : (1.0f + tempoSlider_.load(std::memory_order_relaxed) * pitchRange_.load(std::memory_order_relaxed));
        snap.effectiveRatio = clampRatio(currentRatio + pitchBendNudge_.load(std::memory_order_relaxed));
    }

    const double bpm = baseBpm_.load(std::memory_order_relaxed);
    snap.effectiveBpm = bpm > 0.0 ? static_cast<float>(bpm * snap.effectiveRatio) : 0.0f;

    if (bpm > 0.0) {
        const double framesPerBeat = (60.0 / bpm) * static_cast<double>(kCanonicalSampleRate);
        const int64_t downbeat = downbeatFrame_.load(std::memory_order_relaxed);
        const double beatsFromDownbeat = (static_cast<double>(snap.playheadFrame) - static_cast<double>(downbeat)) / framesPerBeat;
        double frac = beatsFromDownbeat - std::floor(beatsFromDownbeat);
        if (frac < 0.0) frac += 1.0;
        snap.beatPhase = static_cast<float>(frac);
        int barBeat = static_cast<int>(std::floor(beatsFromDownbeat)) % 4;
        if (barBeat < 0) barBeat += 4;
        snap.barBeatIndex = barBeat;
    }

    snap.vuLeft = vuLeft_.load(std::memory_order_relaxed);
    snap.vuRight = vuRight_.load(std::memory_order_relaxed);
    return snap;
}

} // namespace mixdeck
