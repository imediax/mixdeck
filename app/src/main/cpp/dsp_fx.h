#pragma once

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <cstring>

namespace mixdeck {

/**
 * Pre-allocated zero-allocation live DJ FX unit supporting:
 *  1 = Echo (beat-synced stereo feedback delay, post-fader tail!)
 *  2 = Flanger (LFO-modulated stereo comb delay)
 *  3 = Reverb (8-comb + 4-allpass stereo Freeverb, post-fader tail!)
 *  4 = Beat Roll (Slip-mode live capture loop buffer)
 */
class DeckFxUnit {
public:
    static constexpr int32_t kMaxEchoFrames = 88200;     // 2.0s @ 44.1 kHz
    static constexpr int32_t kMaxFlangerFrames = 1024;   // ~23 ms
    static constexpr int32_t kMaxRollFrames = 176400;    // 4.0s @ 44.1 kHz

    DeckFxUnit() {
        reset();
    }

    void reset() noexcept {
        echoBuf_.fill(0.0f);
        flangerBuf_.fill(0.0f);
        rollBuf_.fill(0.0f);
        for (int i = 0; i < 8; ++i) {
            combBufL_[i].fill(0.0f);
            combBufR_[i].fill(0.0f);
            combIdxL_[i] = 0;
            combIdxR_[i] = 0;
            combStoreL_[i] = 0.0f;
            combStoreR_[i] = 0.0f;
        }
        for (int i = 0; i < 4; ++i) {
            allpassBufL_[i].fill(0.0f);
            allpassBufR_[i].fill(0.0f);
            allpassIdxL_[i] = 0;
            allpassIdxR_[i] = 0;
        }
        echoWrite_ = 0;
        flangerWrite_ = 0;
        rollWrite_ = 0;
        rollLatched_ = false;
        lfoPhase_ = 0.0f;
    }

    /**
     * Pre-fader inline processing for Flanger and Slip-mode Beat Roll.
     */
    inline void processPreFader(
        int fxType,
        bool enabled,
        float xParam,
        float yWetDry,
        float beatDivision,
        float bpm,
        float inL,
        float inR,
        float& outL,
        float& outR) noexcept {
        // Always record live input into Beat Roll ring buffer so engagement is instantaneous
        rollBuf_[rollWrite_ * 2] = inL;
        rollBuf_[rollWrite_ * 2 + 1] = inR;

        if (enabled && fxType == 4) {
            // Slip-mode Beat Roll
            if (!rollLatched_) {
                const float effBpm = bpm > 10.0f ? bpm : 120.0f;
                const float beats = std::clamp(beatDivision, 0.125f, 1.0f);
                const int32_t rawLen = static_cast<int32_t>((beats * 60.0f / effBpm) * 44100.0f);
                rollLen_ = std::clamp(rawLen, 1024, kMaxRollFrames - 64);
                rollStart_ = (rollWrite_ - rollLen_ + kMaxRollFrames) % kMaxRollFrames;
                rollPlayOffset_ = 0;
                rollLatched_ = true;
            }
            const int32_t readIdx = (rollStart_ + rollPlayOffset_) % kMaxRollFrames;
            float rL = rollBuf_[readIdx * 2];
            float rR = rollBuf_[readIdx * 2 + 1];
            // 16-sample wrap edge smoothing
            if (rollPlayOffset_ < 16) {
                const float f = static_cast<float>(rollPlayOffset_) / 16.0f;
                rL *= f;
                rR *= f;
            } else if (rollLen_ - rollPlayOffset_ <= 16) {
                const float f = static_cast<float>(rollLen_ - rollPlayOffset_) / 16.0f;
                rL *= f;
                rR *= f;
            }
            rollPlayOffset_ = (rollPlayOffset_ + 1) % rollLen_;
            const float wet = std::clamp(yWetDry > 0.05f ? yWetDry : 1.0f, 0.0f, 1.0f);
            outL = inL * (1.0f - wet) + rL * wet;
            outR = inR * (1.0f - wet) + rR * wet;
        } else {
            rollLatched_ = false;
            outL = inL;
            outR = inR;
        }
        rollWrite_ = (rollWrite_ + 1) % kMaxRollFrames;

        // Flanger (pre-fader insert)
        if (enabled && fxType == 2 && yWetDry > 0.005f) {
            const float rateHz = 0.15f + xParam * 3.35f;
            lfoPhase_ += (2.0f * 3.14159265f * rateHz) / 44100.0f;
            if (lfoPhase_ > 6.2831853f) lfoPhase_ -= 6.2831853f;
            const float modL = 0.5f + 0.5f * std::sin(lfoPhase_);
            const float modR = 0.5f + 0.5f * std::sin(lfoPhase_ + 1.5707963f);

            const float delayL = (0.5f + modL * 6.5f) * 44.1f; // 0.5..7.0 ms
            const float delayR = (0.5f + modR * 6.5f) * 44.1f;

            const float dL = readFlanger(delayL, 0);
            const float dR = readFlanger(delayR, 1);

            flangerBuf_[flangerWrite_ * 2] = std::clamp(outL + dL * 0.55f, -1.5f, 1.5f);
            flangerBuf_[flangerWrite_ * 2 + 1] = std::clamp(outR + dR * 0.55f, -1.5f, 1.5f);
            flangerWrite_ = (flangerWrite_ + 1) % kMaxFlangerFrames;

            const float wet = std::clamp(yWetDry, 0.0f, 1.0f);
            outL = outL * (1.0f - wet * 0.5f) + dL * wet * 0.7f;
            outR = outR * (1.0f - wet * 0.5f) + dR * wet * 0.7f;
        } else {
            flangerBuf_[flangerWrite_ * 2] = outL;
            flangerBuf_[flangerWrite_ * 2 + 1] = outR;
            flangerWrite_ = (flangerWrite_ + 1) % kMaxFlangerFrames;
        }
    }

    /**
     * Post-fader wet return processing for Echo (type 1) and Reverb (type 3).
     * Even when the channel fader or crossfader cuts to 0.0, existing delay/reverb
     * energy rings out naturally (classic DJ "echo out").
     */
    inline void processPostFaderSend(
        int fxType,
        bool enabled,
        float xParam,
        float yWetDry,
        float beatDivision,
        float bpm,
        float sendL,
        float sendR,
        float& addWetL,
        float& addWetR) noexcept {
        // --- ECHO ---
        const float effBpm = bpm > 10.0f ? bpm : 120.0f;
        const float beats = std::clamp(beatDivision, 0.125f, 1.0f);
        const int32_t delayFrames = std::clamp(
            static_cast<int32_t>((beats * 60.0f / effBpm) * 44100.0f),
            2000,
            kMaxEchoFrames - 1
        );
        const int32_t echoRead = (echoWrite_ - delayFrames + kMaxEchoFrames) % kMaxEchoFrames;
        const float eL = echoBuf_[echoRead * 2];
        const float eR = echoBuf_[echoRead * 2 + 1];

        const bool echoActive = enabled && fxType == 1 && yWetDry > 0.005f;
        const float feedback = 0.25f + xParam * 0.58f;
        // 1-pole HPF in feedback loop (~350 Hz) prevents muddy low-end runaway
        echoHpL_ += (eL - echoHpL_) * 0.048f;
        echoHpR_ += (eR - echoHpR_) * 0.048f;
        const float fbL = (eL - echoHpL_) * feedback;
        const float fbR = (eR - echoHpR_) * feedback;

        echoBuf_[echoWrite_ * 2] = std::clamp((echoActive ? sendL * yWetDry : 0.0f) + fbL, -1.5f, 1.5f);
        echoBuf_[echoWrite_ * 2 + 1] = std::clamp((echoActive ? sendR * yWetDry : 0.0f) + fbR, -1.5f, 1.5f);
        echoWrite_ = (echoWrite_ + 1) % kMaxEchoFrames;

        // --- REVERB (Freeverb 8-comb + 4-allpass stereo) ---
        const bool revActive = enabled && fxType == 3 && yWetDry > 0.005f;
        const float revIn = revActive ? (sendL + sendR) * 0.015f * yWetDry : 0.0f;
        const float roomSize = 0.55f + xParam * 0.37f;
        constexpr float damp1 = 0.28f;
        constexpr float damp2 = 1.0f - damp1;

        float revL = 0.0f, revR = 0.0f;
        for (int i = 0; i < 8; ++i) {
            const int lenL = kCombLens[i];
            const int lenR = kCombLens[i] + 23;
            const int idxL = combIdxL_[i];
            const int idxR = combIdxR_[i];
            const float outCL = combBufL_[i][idxL];
            const float outCR = combBufR_[i][idxR];
            combStoreL_[i] = outCL * damp2 + combStoreL_[i] * damp1;
            combStoreR_[i] = outCR * damp2 + combStoreR_[i] * damp1;
            combBufL_[i][idxL] = revIn + combStoreL_[i] * roomSize;
            combBufR_[i][idxR] = revIn + combStoreR_[i] * roomSize;
            combIdxL_[i] = (idxL + 1 >= lenL) ? 0 : idxL + 1;
            combIdxR_[i] = (idxR + 1 >= lenR) ? 0 : idxR + 1;
            revL += outCL;
            revR += outCR;
        }
        for (int i = 0; i < 4; ++i) {
            const int lenL = kAllpassLens[i];
            const int lenR = kAllpassLens[i] + 23;
            const int idxL = allpassIdxL_[i];
            const int idxR = allpassIdxR_[i];
            const float bufL = allpassBufL_[i][idxL];
            const float bufR = allpassBufR_[i][idxR];
            const float nextL = -revL + bufL;
            const float nextR = -revR + bufR;
            allpassBufL_[i][idxL] = revL + bufL * 0.5f;
            allpassBufR_[i][idxR] = revR + bufR * 0.5f;
            allpassIdxL_[i] = (idxL + 1 >= lenL) ? 0 : idxL + 1;
            allpassIdxR_[i] = (idxR + 1 >= lenR) ? 0 : idxR + 1;
            revL = nextL;
            revR = nextR;
        }

        addWetL = eL + revL * 1.4f;
        addWetR = eR + revR * 1.4f;
    }

private:
    static constexpr int kCombLens[8] = {1116, 1188, 1277, 1356, 1422, 1491, 1557, 1617};
    static constexpr int kAllpassLens[4] = {556, 441, 341, 225};

    inline float readFlanger(float delayFrames, int ch) const noexcept {
        float readPos = static_cast<float>(flangerWrite_) - delayFrames;
        if (readPos < 0.0f) readPos += static_cast<float>(kMaxFlangerFrames);
        const int i0 = static_cast<int>(readPos) % kMaxFlangerFrames;
        const int i1 = (i0 + 1) % kMaxFlangerFrames;
        const float frac = readPos - std::floor(readPos);
        const float s0 = flangerBuf_[i0 * 2 + ch];
        const float s1 = flangerBuf_[i1 * 2 + ch];
        return s0 + (s1 - s0) * frac;
    }

    std::array<float, kMaxEchoFrames * 2> echoBuf_{};
    int32_t echoWrite_ = 0;
    float echoHpL_ = 0.0f, echoHpR_ = 0.0f;

    std::array<float, kMaxFlangerFrames * 2> flangerBuf_{};
    int32_t flangerWrite_ = 0;
    float lfoPhase_ = 0.0f;

    std::array<float, kMaxRollFrames * 2> rollBuf_{};
    int32_t rollWrite_ = 0;
    int32_t rollStart_ = 0;
    int32_t rollLen_ = 11025;
    int32_t rollPlayOffset_ = 0;
    bool rollLatched_ = false;

    std::array<std::array<float, 1700>, 8> combBufL_{};
    std::array<std::array<float, 1700>, 8> combBufR_{};
    int combIdxL_[8]{};
    int combIdxR_[8]{};
    float combStoreL_[8]{};
    float combStoreR_[8]{};

    std::array<std::array<float, 600>, 4> allpassBufL_{};
    std::array<std::array<float, 600>, 4> allpassBufR_{};
    int allpassIdxL_[4]{};
    int allpassIdxR_[4]{};
};

} // namespace mixdeck
