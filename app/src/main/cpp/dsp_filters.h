#pragma once

#include <algorithm>
#include <cmath>

namespace mixdeck {

constexpr float kPi = 3.14159265358979323846f;

struct StereoBiquad {
    float b0 = 1.0f, b1 = 0.0f, b2 = 0.0f;
    float a1 = 0.0f, a2 = 0.0f;
    float z1L = 0.0f, z2L = 0.0f;
    float z1R = 0.0f, z2R = 0.0f;

    void setLowpass(float freqHz, float sampleRate, float q = 0.70710678f) noexcept {
        const float w0 = 2.0f * kPi * freqHz / sampleRate;
        const float cosw = std::cos(w0);
        const float alpha = std::sin(w0) / (2.0f * q);
        const float invA0 = 1.0f / (1.0f + alpha);
        b0 = ((1.0f - cosw) * 0.5f) * invA0;
        b1 = (1.0f - cosw) * invA0;
        b2 = b0;
        a1 = (-2.0f * cosw) * invA0;
        a2 = (1.0f - alpha) * invA0;
    }

    void setHighpass(float freqHz, float sampleRate, float q = 0.70710678f) noexcept {
        const float w0 = 2.0f * kPi * freqHz / sampleRate;
        const float cosw = std::cos(w0);
        const float alpha = std::sin(w0) / (2.0f * q);
        const float invA0 = 1.0f / (1.0f + alpha);
        b0 = ((1.0f + cosw) * 0.5f) * invA0;
        b1 = -(1.0f + cosw) * invA0;
        b2 = b0;
        a1 = (-2.0f * cosw) * invA0;
        a2 = (1.0f - alpha) * invA0;
    }

    inline void process(float inL, float inR, float& outL, float& outR) noexcept {
        const float yL = b0 * inL + z1L;
        z1L = b1 * inL - a1 * yL + z2L;
        z2L = b2 * inL - a2 * yL;
        if (std::fabs(z1L) < 1e-20f) z1L = 0.0f;
        if (std::fabs(z2L) < 1e-20f) z2L = 0.0f;

        const float yR = b0 * inR + z1R;
        z1R = b1 * inR - a1 * yR + z2R;
        z2R = b2 * inR - a2 * yR;
        if (std::fabs(z1R) < 1e-20f) z1R = 0.0f;
        if (std::fabs(z2R) < 1e-20f) z2R = 0.0f;

        outL = yL;
        outR = yR;
    }
};

/**
 * 3-band full-kill 4th-order Linkwitz-Riley (LR4) DJ EQ at 250 Hz / 2500 Hz.
 * Zero heap allocation, zipper-smoothed gains, exact 0.0 (-inf dB) full kill.
 */
class LinkwitzRileyEq3 {
public:
    explicit LinkwitzRileyEq3(float sampleRate = 44100.0f) {
        init(sampleRate);
    }

    void init(float sampleRate) noexcept {
        lpLow1_.setLowpass(250.0f, sampleRate);
        lpLow2_.setLowpass(250.0f, sampleRate);
        hpLow1_.setHighpass(250.0f, sampleRate);
        hpLow2_.setHighpass(250.0f, sampleRate);

        lpHigh1_.setLowpass(2500.0f, sampleRate);
        lpHigh2_.setLowpass(2500.0f, sampleRate);
        hpHigh1_.setHighpass(2500.0f, sampleRate);
        hpHigh2_.setHighpass(2500.0f, sampleRate);

        // ~5 ms smoothing constant at 44.1 kHz
        smoothAlpha_ = 1.0f - std::exp(-1.0f / (0.005f * sampleRate));
    }

    static float knobToGain(float knob, bool killed) noexcept {
        if (killed) return 0.0f;
        const float k = std::clamp(knob, 0.0f, 1.0f);
        if (k <= 0.5f) {
            const float x = k * 2.0f;
            return x * x; // 0.0 at full cut, 1.0 at 0 dB center
        }
        return 1.0f + (k - 0.5f) * 2.0f; // 1.0 at center, 2.0 (+6 dB) at max
    }

    inline void process(
        float inL, float inR,
        float targetLow, float targetMid, float targetHigh,
        float& outL, float& outR) noexcept {
        curLow_ += (targetLow - curLow_) * smoothAlpha_;
        curMid_ += (targetMid - curMid_) * smoothAlpha_;
        curHigh_ += (targetHigh - curHigh_) * smoothAlpha_;

        float tL, tR, lowL, lowR, restL, restR;
        lpLow1_.process(inL, inR, tL, tR);
        lpLow2_.process(tL, tR, lowL, lowR);

        hpLow1_.process(inL, inR, tL, tR);
        hpLow2_.process(tL, tR, restL, restR);

        float midL, midR, highL, highR;
        lpHigh1_.process(restL, restR, tL, tR);
        lpHigh2_.process(tL, tR, midL, midR);

        hpHigh1_.process(restL, restR, tL, tR);
        hpHigh2_.process(tL, tR, highL, highR);

        outL = lowL * curLow_ + midL * curMid_ + highL * curHigh_;
        outR = lowR * curLow_ + midR * curMid_ + highR * curHigh_;
    }

private:
    StereoBiquad lpLow1_, lpLow2_;
    StereoBiquad hpLow1_, hpLow2_;
    StereoBiquad lpHigh1_, lpHigh2_;
    StereoBiquad hpHigh1_, hpHigh2_;
    float curLow_ = 1.0f, curMid_ = 1.0f, curHigh_ = 1.0f;
    float smoothAlpha_ = 0.0045f;
};

/**
 * Bipolar resonant Cytomic/TPT State Variable Filter (Q = 1.8).
 * value in [0.48, 0.52] = bypassed dry signal.
 * value < 0.48 = LPF (20 kHz -> 80 Hz); value > 0.52 = HPF (30 Hz -> 12 kHz).
 */
class BipolarSvfFilter {
public:
    explicit BipolarSvfFilter(float sampleRate = 44100.0f) : sampleRate_(sampleRate) {
        smoothAlpha_ = 1.0f - std::exp(-1.0f / (0.006f * sampleRate));
    }

    inline void process(float inL, float inR, float targetValue, float& outL, float& outR) noexcept {
        curVal_ += (std::clamp(targetValue, 0.0f, 1.0f) - curVal_) * smoothAlpha_;
        if (curVal_ >= 0.48f && curVal_ <= 0.52f) {
            outL = inL;
            outR = inR;
            return;
        }

        const bool isLpf = curVal_ < 0.48f;
        float freqHz;
        if (isLpf) {
            const float norm = curVal_ / 0.48f; // 0 (80 Hz) .. 1 (20 kHz)
            freqHz = 80.0f * std::pow(20000.0f / 80.0f, norm);
        } else {
            const float norm = (curVal_ - 0.52f) / 0.48f; // 0 (30 Hz) .. 1 (12 kHz)
            freqHz = 30.0f * std::pow(12000.0f / 30.0f, norm);
        }
        freqHz = std::clamp(freqHz, 25.0f, sampleRate_ * 0.45f);

        const float g = std::tan(kPi * freqHz / sampleRate_);
        constexpr float k = 1.0f / 1.8f; // Resonant Q = 1.8
        const float a1 = 1.0f / (1.0f + g * (g + k));
        const float a2 = g * a1;
        const float a3 = g * a2;

        // Left
        const float v3L = inL - ic2eqL_;
        const float v1L = a1 * ic1eqL_ + a2 * v3L;
        const float v2L = ic2eqL_ + a2 * ic1eqL_ + a3 * v3L;
        ic1eqL_ = 2.0f * v1L - ic1eqL_;
        ic2eqL_ = 2.0f * v2L - ic2eqL_;
        if (std::fabs(ic1eqL_) < 1e-20f) ic1eqL_ = 0.0f;
        if (std::fabs(ic2eqL_) < 1e-20f) ic2eqL_ = 0.0f;
        outL = isLpf ? v2L : (inL - k * v1L - v2L);

        // Right
        const float v3R = inR - ic2eqR_;
        const float v1R = a1 * ic1eqR_ + a2 * v3R;
        const float v2R = ic2eqR_ + a2 * ic1eqR_ + a3 * v3R;
        ic1eqR_ = 2.0f * v1R - ic1eqR_;
        ic2eqR_ = 2.0f * v2R - ic2eqR_;
        if (std::fabs(ic1eqR_) < 1e-20f) ic1eqR_ = 0.0f;
        if (std::fabs(ic2eqR_) < 1e-20f) ic2eqR_ = 0.0f;
        outR = isLpf ? v2R : (inR - k * v1R - v2R);
    }

private:
    float sampleRate_ = 44100.0f;
    float ic1eqL_ = 0.0f, ic2eqL_ = 0.0f;
    float ic1eqR_ = 0.0f, ic2eqR_ = 0.0f;
    float curVal_ = 0.5f;
    float smoothAlpha_ = 0.004f;
};

} // namespace mixdeck
