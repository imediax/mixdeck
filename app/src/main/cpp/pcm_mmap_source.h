#pragma once

#include <array>
#include <cstdint>
#include <memory>
#include <string>

namespace mixdeck {

/**
 * Read-only memory-mapped source for canonical 44.1 kHz stereo int16 PCM files
 * (either headerless `.pcm` or RIFF/WAVE `.wav`).
 */
class PcmMmapSource {
public:
    ~PcmMmapSource();

    PcmMmapSource(const PcmMmapSource&) = delete;
    PcmMmapSource& operator=(const PcmMmapSource&) = delete;

    static std::unique_ptr<PcmMmapSource> openRawPcm(const std::string& path);
    static std::unique_ptr<PcmMmapSource> openWavPcm16Stereo44k(const std::string& path);

    int64_t totalFrames() const noexcept { return totalFrames_; }

    void readFrame(int64_t frameIndex, float& outL, float& outR) const noexcept {
        if (frameIndex < 0 || frameIndex >= totalFrames_) {
            outL = 0.0f;
            outR = 0.0f;
            return;
        }
        const int16_t* p = samples_ + static_cast<size_t>(frameIndex) * 2;
        constexpr float kInv = 1.0f / 32768.0f;
        outL = static_cast<float>(p[0]) * kInv;
        outR = static_cast<float>(p[1]) * kInv;
    }

    /** 4-point Catmull-Rom / Hermite cubic interpolation for smooth scratching. */
    void readInterpolated(double framePos, float& outL, float& outR) const noexcept;

private:
    PcmMmapSource(void* mapPtr, size_t mapBytes, const int16_t* samples, int64_t totalFrames);

    void* mapPtr_ = nullptr;
    size_t mapBytes_ = 0;
    const int16_t* samples_ = nullptr;
    int64_t totalFrames_ = 0;
};

struct StemMmapSet {
    // Exact order matching HTDemucs: [0 = drums, 1 = bass, 2 = other, 3 = vocals]
    std::array<std::unique_ptr<PcmMmapSource>, 4> stems;
    int64_t totalFrames = 0;
    int64_t windowStartFrame = 0;
    int64_t windowFrameCount = 0;
    bool isWindowed = false;

    static std::unique_ptr<StemMmapSet> open(const std::array<std::string, 4>& wavPaths);
    static std::unique_ptr<StemMmapSet> openWindowed(
        const std::array<std::string, 4>& wavPaths,
        int64_t windowStartFrame,
        bool isWindowed);

    bool containsFrame(int64_t globalFrame) const noexcept {
        return globalFrame >= windowStartFrame &&
               globalFrame < (windowStartFrame + windowFrameCount);
    }

    void readMixedFrame(
        int64_t frameIndex,
        const float gains[4],
        uint32_t mutedMask,
        uint32_t soloMask,
        float& outL,
        float& outR) const noexcept;

    void readMixedInterpolated(
        double framePos,
        const float gains[4],
        uint32_t mutedMask,
        uint32_t soloMask,
        float& outL,
        float& outR) const noexcept;
};

} // namespace mixdeck
