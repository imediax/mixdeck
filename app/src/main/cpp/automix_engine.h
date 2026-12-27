#pragma once

#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <cstdint>

namespace mixdeck {

enum class AutoMixEngineState : int32_t {
    IDLE = 0,
    ARMED = 1,
    RUNNING = 2,
    COMPLETED = 3,
};

enum class AutoMixRecipeId : int32_t {
    EQ_BASS_SWAP = 0,
    STEM_BLEND = 1,
    STEM_DRUM_BRIDGE = 2,
    ECHO_OUT = 3,
};

struct AutoMixSpec {
    int32_t outDeck = 0;
    int32_t inDeck = 1;
    int32_t recipe = 0;
    int64_t outStartFrame = 0;
    int64_t outEndFrame = 0;
    int64_t inStartFrame = 0;
    float transitionBeats = 64.0f;
    float outStartRatio = 1.0f;
    float outEndRatio = 1.0f;
    float inPitchSemiTones = 0.0f;
    float inGainTrim = 1.0f;
    bool useStemsOut = false;
    bool useStemsIn = false;
    bool useOutLoopRescue = false;
    int64_t outLoopStartFrame = 0;
    int64_t outLoopEndFrame = 0;
};

struct AutoMixFrameTargets {
    float crossfader = 0.5f;
    float outEqLow = 0.5f;
    float outEqMid = 0.5f;
    float outEqHigh = 0.5f;
    bool outLowKill = false;
    float inEqLow = 0.5f;
    float inEqMid = 0.5f;
    float inEqHigh = 0.5f;
    bool inLowKill = false;
    float outFilter = 0.5f;
    float inFilter = 0.5f;
    bool outEchoEnabled = false;
    float outEchoWet = 0.0f;
    float outEchoFeedback = 0.45f;
    float outEchoBeatDiv = 0.5f;
    std::array<float, 4> outStemGains{1.0f, 1.0f, 1.0f, 1.0f}; // [drums, bass, other, vocals]
    std::array<float, 4> inStemGains{1.0f, 1.0f, 1.0f, 1.0f};
    bool updateOutStems = false;
    bool updateInStems = false;
    bool applyOutTempoRamp = false;
    float outTempoRatio = 1.0f;
    bool triggerEchoInDeck = false;
};

struct AutoMixStepResult {
    bool justStarted = false;
    bool justCompleted = false;
    bool isRunning = false;
    AutoMixSpec activeSpec{};
    AutoMixFrameTargets targets{};
    float progress = 0.0f;
};

/**
 * Strictly zero-alloc, zero-lock, double-buffered real-time AutoMix transition engine.
 * JNI threads only publish into the inactive slot + increment armSeq_; the audio thread
 * copies the published slot into audio-thread-owned activeSpec_ and never mutates slots_.
 */
class AutoMixEngine {
public:
    AutoMixEngine() = default;

    void arm(const AutoMixSpec& spec) noexcept {
        // Move to IDLE first so an in-flight audio callback stops stepping the old spec cleanly
        state_.store(static_cast<int32_t>(AutoMixEngineState::IDLE), std::memory_order_release);
        const int writeIdx = 1 - publishedSlot_.load(std::memory_order_acquire);
        slots_[writeIdx] = spec;
        pendingUpgrade_.store(false, std::memory_order_release);
        publishedSlot_.store(writeIdx, std::memory_order_release);
        armSeq_.fetch_add(1u, std::memory_order_release);
        activeOutDeck_.store(spec.outDeck == 1 ? 1 : 0, std::memory_order_relaxed);
        activeRecipe_.store(spec.recipe, std::memory_order_relaxed);
        activeLoopRescue_.store(spec.useOutLoopRescue, std::memory_order_relaxed);
        progress_.store(0.0f, std::memory_order_release);
        state_.store(static_cast<int32_t>(AutoMixEngineState::ARMED), std::memory_order_release);
    }

    bool upgradeStems(int32_t recipe, bool useStemsOut, bool useStemsIn) noexcept {
        if (state_.load(std::memory_order_acquire) != static_cast<int32_t>(AutoMixEngineState::ARMED)) {
            return false;
        }
        upgradeRecipe_.store(recipe, std::memory_order_relaxed);
        upgradeUseOut_.store(useStemsOut, std::memory_order_relaxed);
        upgradeUseIn_.store(useStemsIn, std::memory_order_relaxed);
        pendingUpgrade_.store(true, std::memory_order_release);
        // Re-check after publishing so we report false if RUNNING started concurrently
        if (state_.load(std::memory_order_acquire) != static_cast<int32_t>(AutoMixEngineState::ARMED)) {
            pendingUpgrade_.store(false, std::memory_order_release);
            return false;
        }
        activeRecipe_.store(recipe, std::memory_order_relaxed);
        return true;
    }

    void cancel() noexcept {
        pendingUpgrade_.store(false, std::memory_order_release);
        state_.store(static_cast<int32_t>(AutoMixEngineState::IDLE), std::memory_order_release);
        progress_.store(0.0f, std::memory_order_release);
    }

    int32_t state() const noexcept { return state_.load(std::memory_order_acquire); }
    float progress() const noexcept { return progress_.load(std::memory_order_relaxed); }
    int32_t activeOutDeck() const noexcept { return activeOutDeck_.load(std::memory_order_relaxed); }
    int32_t activeRecipe() const noexcept { return activeRecipe_.load(std::memory_order_relaxed); }
    bool activeUseOutLoopRescue() const noexcept { return activeLoopRescue_.load(std::memory_order_relaxed); }

    AutoMixStepResult step(
        int32_t numFrames,
        double sampleRate,
        bool aPlaying,
        int64_t aPlayheadFrame,
        double aEffBpm,
        bool bPlaying,
        int64_t bPlayheadFrame,
        double bEffBpm) noexcept {
        AutoMixStepResult res;
        const int32_t st = state_.load(std::memory_order_acquire);
        if (st == static_cast<int32_t>(AutoMixEngineState::IDLE) ||
            st == static_cast<int32_t>(AutoMixEngineState::COMPLETED)) {
            return res;
        }

        // Pull newly published arm spec once on the audio thread
        const uint64_t seq = armSeq_.load(std::memory_order_acquire);
        if (seq != seenArmSeq_) {
            const int slot = publishedSlot_.load(std::memory_order_acquire);
            activeSpec_ = slots_[slot];
            seenArmSeq_ = seq;
            elapsedBeats_ = 0.0;
            echoInStarted_ = false;
        }

        const bool outPlaying = (activeSpec_.outDeck == 0) ? aPlaying : bPlaying;
        const int64_t outPlayheadFrame = (activeSpec_.outDeck == 0) ? aPlayheadFrame : bPlayheadFrame;
        const double outEffBpm = (activeSpec_.outDeck == 0) ? aEffBpm : bEffBpm;

        if (st == static_cast<int32_t>(AutoMixEngineState::ARMED)) {
            if (pendingUpgrade_.exchange(false, std::memory_order_acq_rel)) {
                activeSpec_.recipe = upgradeRecipe_.load(std::memory_order_relaxed);
                activeSpec_.useStemsOut = upgradeUseOut_.load(std::memory_order_relaxed);
                activeSpec_.useStemsIn = upgradeUseIn_.load(std::memory_order_relaxed);
                activeRecipe_.store(activeSpec_.recipe, std::memory_order_relaxed);
            }
            if (outPlaying && outPlayheadFrame >= activeSpec_.outStartFrame) {
                elapsedBeats_ = 0.0;
                echoInStarted_ = false;
                state_.store(static_cast<int32_t>(AutoMixEngineState::RUNNING), std::memory_order_release);
                res.justStarted = true;
                res.isRunning = true;
                res.activeSpec = activeSpec_;
                res.progress = 0.0f;
                bool triggerIn = false;
                res.targets = evaluate(activeSpec_, 0.0f, triggerIn);
                res.targets.triggerEchoInDeck = triggerIn;
                progress_.store(0.0f, std::memory_order_release);
                return res;
            }
            return res;
        }

        // RUNNING: advance monotonically in musical beats even if outLoopRescue wraps playhead
        const double clampedBpm = std::clamp(outEffBpm > 10.0 ? outEffBpm : 120.0, 40.0, 260.0);
        const double safeSr = sampleRate > 1000.0 ? sampleRate : 44100.0;
        elapsedBeats_ += (static_cast<double>(numFrames) / safeSr) * (clampedBpm / 60.0);
        const double totalBeats = std::max(4.0, static_cast<double>(activeSpec_.transitionBeats));
        const float p = static_cast<float>(std::clamp(elapsedBeats_ / totalBeats, 0.0, 1.0));
        progress_.store(p, std::memory_order_release);

        res.activeSpec = activeSpec_;
        res.progress = p;
        res.isRunning = true;
        bool triggerIn = false;
        res.targets = evaluate(activeSpec_, p, triggerIn);
        res.targets.triggerEchoInDeck = triggerIn;

        if (p >= 1.0f) {
            state_.store(static_cast<int32_t>(AutoMixEngineState::COMPLETED), std::memory_order_release);
            res.justCompleted = true;
            res.isRunning = false;
        }
        return res;
    }

private:
    static float clamp01(float v) noexcept {
        return std::clamp(v, 0.0f, 1.0f);
    }

    static float lerp(float a, float b, float t) noexcept {
        return a + (b - a) * clamp01(t);
    }

    static float smoothstep(float edge0, float edge1, float x) noexcept {
        const float t = clamp01((x - edge0) / std::max(1e-5f, edge1 - edge0));
        return t * t * (3.0f - 2.0f * t);
    }

    AutoMixFrameTargets evaluate(const AutoMixSpec& spec, float p, bool& triggerEchoIn) noexcept {
        AutoMixFrameTargets t;
        triggerEchoIn = false;
        const float outXf = (spec.outDeck == 0) ? 0.0f : 1.0f;
        const float inXf = (spec.inDeck == 0) ? 0.0f : 1.0f;

        const float ratioDiff = std::fabs(spec.outStartRatio - spec.outEndRatio);
        if (spec.recipe != static_cast<int32_t>(AutoMixRecipeId::ECHO_OUT) && ratioDiff > 0.002f) {
            t.applyOutTempoRamp = true;
            if (ratioDiff <= 0.04f) {
                t.outTempoRatio = (p < 0.75f) ? spec.outStartRatio : lerp(spec.outStartRatio, spec.outEndRatio, (p - 0.75f) / 0.25f);
            } else {
                t.outTempoRatio = lerp(spec.outStartRatio, spec.outEndRatio, p);
            }
        }

        switch (static_cast<AutoMixRecipeId>(spec.recipe)) {
            case AutoMixRecipeId::STEM_BLEND: {
                if (p < 0.25f) {
                    t.crossfader = lerp(outXf, 0.5f, smoothstep(0.0f, 0.25f, p));
                } else if (p > 0.85f) {
                    t.crossfader = lerp(0.5f, inXf, smoothstep(0.85f, 1.0f, p));
                } else {
                    t.crossfader = 0.5f;
                }

                t.updateOutStems = spec.useStemsOut;
                t.updateInStems = spec.useStemsIn;

                const float bassSwap = smoothstep(0.48f, 0.52f, p);
                t.outStemGains[0] = (p < 0.25f) ? 1.0f : (p < 0.50f ? lerp(1.0f, 0.35f, smoothstep(0.25f, 0.50f, p)) : lerp(0.35f, 0.0f, smoothstep(0.50f, 0.85f, p)));
                t.outStemGains[1] = 1.0f - bassSwap;
                t.outStemGains[2] = lerp(1.0f, 0.0f, smoothstep(0.50f, 0.85f, p));
                t.outStemGains[3] = lerp(1.0f, 0.0f, smoothstep(0.25f, 0.50f, p));

                t.inStemGains[0] = (p < 0.25f) ? lerp(0.0f, 0.85f, smoothstep(0.0f, 0.25f, p)) : lerp(0.85f, 1.0f, smoothstep(0.25f, 0.50f, p));
                t.inStemGains[1] = bassSwap;
                t.inStemGains[2] = (p < 0.25f) ? 0.0f : (p < 0.50f ? lerp(0.0f, 0.65f, smoothstep(0.25f, 0.50f, p)) : lerp(0.65f, 1.0f, smoothstep(0.50f, 0.85f, p)));
                t.inStemGains[3] = lerp(0.0f, 1.0f, smoothstep(0.50f, 0.85f, p));

                t.outFilter = lerp(0.50f, 0.72f, smoothstep(0.50f, 0.88f, p));
                break;
            }

            case AutoMixRecipeId::STEM_DRUM_BRIDGE: {
                if (p < 0.35f) {
                    t.crossfader = lerp(outXf, 0.5f, smoothstep(0.0f, 0.35f, p));
                } else if (p > 0.65f) {
                    t.crossfader = lerp(0.5f, inXf, smoothstep(0.65f, 1.0f, p));
                } else {
                    t.crossfader = 0.5f;
                }

                t.updateOutStems = spec.useStemsOut;
                t.updateInStems = spec.useStemsIn;

                const float bassSwap = smoothstep(0.35f, 0.55f, p);
                const float melOut = smoothstep(0.0f, 0.35f, p);
                const float melIn = smoothstep(0.55f, 1.0f, p);

                t.outStemGains[0] = lerp(1.0f, 0.0f, smoothstep(0.55f, 1.0f, p));
                t.outStemGains[1] = 1.0f - bassSwap;
                t.outStemGains[2] = 1.0f - melOut;
                t.outStemGains[3] = 1.0f - melOut;

                t.inStemGains[0] = lerp(0.0f, 1.0f, smoothstep(0.0f, 0.35f, p));
                t.inStemGains[1] = bassSwap;
                t.inStemGains[2] = melIn;
                t.inStemGains[3] = melIn;

                t.outEchoEnabled = p < 0.70f;
                t.outEchoWet = (p < 0.35f) ? lerp(0.0f, 0.35f, smoothstep(0.0f, 0.35f, p)) : lerp(0.35f, 0.0f, smoothstep(0.35f, 0.70f, p));
                t.outEchoFeedback = 0.48f;
                t.outEchoBeatDiv = 0.5f;
                break;
            }

            case AutoMixRecipeId::ECHO_OUT: {
                if (p < 0.75f) {
                    t.crossfader = outXf;
                    t.outEchoEnabled = true;
                    t.outEchoWet = lerp(0.0f, 0.65f, smoothstep(0.0f, 0.75f, p));
                    t.outEchoFeedback = 0.58f;
                    t.outEchoBeatDiv = 0.5f;
                    t.outFilter = lerp(0.50f, 0.78f, smoothstep(0.0f, 0.75f, p));
                } else {
                    if (!echoInStarted_) {
                        echoInStarted_ = true;
                        triggerEchoIn = true;
                    }
                    t.crossfader = lerp(outXf, inXf, smoothstep(0.75f, 0.80f, p));
                    t.outEchoEnabled = true;
                    t.outEchoWet = lerp(0.65f, 0.0f, smoothstep(0.75f, 1.0f, p));
                    t.outEchoFeedback = 0.55f;
                    t.outEchoBeatDiv = 0.5f;
                    t.outFilter = 0.78f;
                }
                break;
            }

            case AutoMixRecipeId::EQ_BASS_SWAP:
            default: {
                t.crossfader = lerp(outXf, inXf, smoothstep(0.0f, 1.0f, p));
                const float bassSwap = smoothstep(0.48f, 0.52f, p);
                t.outEqLow = lerp(0.50f, 0.0f, bassSwap);
                t.outLowKill = p >= 0.52f;
                t.inEqLow = lerp(0.0f, 0.50f, bassSwap);
                t.inLowKill = p < 0.46f;

                t.inEqMid = lerp(0.25f, 0.50f, smoothstep(0.0f, 0.48f, p));
                t.inEqHigh = lerp(0.30f, 0.50f, smoothstep(0.0f, 0.48f, p));
                t.outEqMid = lerp(0.50f, 0.15f, smoothstep(0.52f, 1.0f, p));
                t.outEqHigh = lerp(0.50f, 0.15f, smoothstep(0.52f, 1.0f, p));
                t.outFilter = lerp(0.50f, 0.72f, smoothstep(0.52f, 1.0f, p));
                break;
            }
        }
        return t;
    }

    AutoMixSpec slots_[2]{};
    std::atomic<int> publishedSlot_{0};
    std::atomic<uint64_t> armSeq_{0};
    std::atomic<int32_t> state_{0};
    std::atomic<float> progress_{0.0f};
    std::atomic<int32_t> activeOutDeck_{0};
    std::atomic<int32_t> activeRecipe_{0};
    std::atomic<bool> activeLoopRescue_{false};

    std::atomic<bool> pendingUpgrade_{false};
    std::atomic<int32_t> upgradeRecipe_{0};
    std::atomic<bool> upgradeUseOut_{false};
    std::atomic<bool> upgradeUseIn_{false};

    // Audio thread ONLY
    AutoMixSpec activeSpec_{};
    uint64_t seenArmSeq_ = 0;
    double elapsedBeats_ = 0.0;
    bool echoInStarted_ = false;
};

} // namespace mixdeck
