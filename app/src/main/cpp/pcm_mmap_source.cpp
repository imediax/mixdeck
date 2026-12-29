#include "pcm_mmap_source.h"

#include <android/log.h>
#include <cmath>
#include <cstring>
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

namespace mixdeck {

namespace {
constexpr const char* kTag = "MixDeckMmap";

uint32_t readLe32(const uint8_t* p) {
    return static_cast<uint32_t>(p[0]) |
           (static_cast<uint32_t>(p[1]) << 8) |
           (static_cast<uint32_t>(p[2]) << 16) |
           (static_cast<uint32_t>(p[3]) << 24);
}

uint16_t readLe16(const uint8_t* p) {
    return static_cast<uint16_t>(p[0]) |
           (static_cast<uint16_t>(p[1]) << 8);
}

float hermite(float y0, float y1, float y2, float y3, float t) noexcept {
    const float c0 = y1;
    const float c1 = 0.5f * (y2 - y0);
    const float c2 = y0 - 2.5f * y1 + 2.0f * y2 - 0.5f * y3;
    const float c3 = 0.5f * (y3 - y0) + 1.5f * (y1 - y2);
    return ((c3 * t + c2) * t + c1) * t + c0;
}

} // namespace

PcmMmapSource::PcmMmapSource(void* mapPtr, size_t mapBytes, const int16_t* samples, int64_t totalFrames)
    : mapPtr_(mapPtr), mapBytes_(mapBytes), samples_(samples), totalFrames_(totalFrames) {}

PcmMmapSource::~PcmMmapSource() {
    if (mapPtr_ != nullptr && mapPtr_ != MAP_FAILED && mapBytes_ > 0) {
        munmap(mapPtr_, mapBytes_);
    }
}

std::unique_ptr<PcmMmapSource> PcmMmapSource::openRawPcm(const std::string& path) {
    const int fd = open(path.c_str(), O_RDONLY);
    if (fd < 0) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "Failed to open PCM: %s", path.c_str());
        return nullptr;
    }
    struct stat st{};
    if (fstat(fd, &st) != 0 || st.st_size < 4) {
        close(fd);
        return nullptr;
    }
    const size_t fileSize = static_cast<size_t>(st.st_size);
    void* ptr = mmap(nullptr, fileSize, PROT_READ, MAP_PRIVATE, fd, 0);
    close(fd);
    if (ptr == MAP_FAILED) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "mmap failed for PCM: %s", path.c_str());
        return nullptr;
    }
    const int64_t totalFrames = static_cast<int64_t>(fileSize / 4);
    const auto* samples = reinterpret_cast<const int16_t*>(ptr);
    return std::unique_ptr<PcmMmapSource>(new PcmMmapSource(ptr, fileSize, samples, totalFrames));
}

std::unique_ptr<PcmMmapSource> PcmMmapSource::openWavPcm16Stereo44k(const std::string& path) {
    const int fd = open(path.c_str(), O_RDONLY);
    if (fd < 0) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "Failed to open WAV: %s", path.c_str());
        return nullptr;
    }
    struct stat st{};
    if (fstat(fd, &st) != 0 || st.st_size < 44) {
        close(fd);
        return nullptr;
    }
    const size_t fileSize = static_cast<size_t>(st.st_size);
    void* ptr = mmap(nullptr, fileSize, PROT_READ, MAP_PRIVATE, fd, 0);
    close(fd);
    if (ptr == MAP_FAILED) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "mmap failed for WAV: %s", path.c_str());
        return nullptr;
    }

    const auto* bytes = reinterpret_cast<const uint8_t*>(ptr);
    if (std::memcmp(bytes, "RIFF", 4) != 0 || std::memcmp(bytes + 8, "WAVE", 4) != 0) {
        munmap(ptr, fileSize);
        return nullptr;
    }

    bool foundFmt = false;
    bool foundData = false;
    uint16_t audioFormat = 0;
    uint16_t numChannels = 0;
    uint32_t sampleRate = 0;
    uint16_t bitsPerSample = 0;
    size_t dataOffset = 0;
    size_t dataBytes = 0;

    size_t pos = 12;
    while (pos + 8 <= fileSize) {
        const uint8_t* chunkId = bytes + pos;
        const uint32_t chunkSize = readLe32(bytes + pos + 4);
        const size_t payloadPos = pos + 8;
        if (payloadPos > fileSize) break;
        const size_t available = fileSize - payloadPos;
        const size_t boundedSize = static_cast<size_t>(chunkSize) <= available ? chunkSize : available;

        if (std::memcmp(chunkId, "fmt ", 4) == 0 && boundedSize >= 16) {
            audioFormat = readLe16(bytes + payloadPos);
            numChannels = readLe16(bytes + payloadPos + 2);
            sampleRate = readLe32(bytes + payloadPos + 4);
            bitsPerSample = readLe16(bytes + payloadPos + 14);
            foundFmt = true;
        } else if (std::memcmp(chunkId, "data", 4) == 0) {
            dataOffset = payloadPos;
            dataBytes = boundedSize;
            foundData = true;
            break;
        }

        const size_t paddedSize = static_cast<size_t>(chunkSize) + (chunkSize & 1u);
        if (paddedSize > available) break;
        pos = payloadPos + paddedSize;
    }

    if (!foundFmt || !foundData ||
        audioFormat != 1 || numChannels != 2 || sampleRate != 44100 || bitsPerSample != 16 ||
        dataBytes < 4) {
        __android_log_print(
            ANDROID_LOG_ERROR, kTag,
            "Invalid WAV %s (fmt=%d data=%d af=%u ch=%u sr=%u bps=%u)",
            path.c_str(), foundFmt, foundData, audioFormat, numChannels, sampleRate, bitsPerSample
        );
        munmap(ptr, fileSize);
        return nullptr;
    }

    const int64_t totalFrames = static_cast<int64_t>(dataBytes / 4);
    const auto* samples = reinterpret_cast<const int16_t*>(bytes + dataOffset);
    return std::unique_ptr<PcmMmapSource>(new PcmMmapSource(ptr, fileSize, samples, totalFrames));
}

void PcmMmapSource::readInterpolated(double framePos, float& outL, float& outR) const noexcept {
    if (totalFrames_ <= 0 || framePos < 0.0 || framePos >= static_cast<double>(totalFrames_)) {
        outL = 0.0f;
        outR = 0.0f;
        return;
    }
    const int64_t base = static_cast<int64_t>(std::floor(framePos));
    const float t = static_cast<float>(framePos - static_cast<double>(base));

    float l0, r0, l1, r1, l2, r2, l3, r3;
    readFrame(base - 1, l0, r0);
    readFrame(base,     l1, r1);
    readFrame(base + 1, l2, r2);
    readFrame(base + 2, l3, r3);

    outL = hermite(l0, l1, l2, l3, t);
    outR = hermite(r0, r1, r2, r3, t);
}

std::unique_ptr<StemMmapSet> StemMmapSet::open(const std::array<std::string, 4>& wavPaths) {
    return openWindowed(wavPaths, 0, false);
}

std::unique_ptr<StemMmapSet> StemMmapSet::openWindowed(
    const std::array<std::string, 4>& wavPaths,
    int64_t windowStart,
    bool windowed) {
    auto set = std::make_unique<StemMmapSet>();
    int64_t expectedFrames = -1;
    for (size_t i = 0; i < 4; ++i) {
        auto src = PcmMmapSource::openWavPcm16Stereo44k(wavPaths[i]);
        if (!src) {
            return nullptr;
        }
        if (expectedFrames < 0) {
            expectedFrames = src->totalFrames();
        } else if (src->totalFrames() != expectedFrames) {
            __android_log_print(
                ANDROID_LOG_ERROR, kTag,
                "Stem frame count mismatch at idx=%zu (%lld vs %lld)",
                i, static_cast<long long>(src->totalFrames()), static_cast<long long>(expectedFrames)
            );
            return nullptr;
        }
        set->stems[i] = std::move(src);
    }
    set->totalFrames = expectedFrames;
    set->windowStartFrame = windowStart;
    set->windowFrameCount = expectedFrames;
    set->isWindowed = windowed;
    return set;
}

void StemMmapSet::readMixedFrame(
    int64_t frameIndex,
    const float gains[4],
    uint32_t mutedMask,
    uint32_t soloMask,
    float& outL,
    float& outR) const noexcept {
    const int64_t localIndex = frameIndex - windowStartFrame;
    if (localIndex < 0 || localIndex >= windowFrameCount) {
        outL = 0.0f;
        outR = 0.0f;
        return;
    }
    float sumL = 0.0f;
    float sumR = 0.0f;
    const bool anySolo = (soloMask & 0xFu) != 0u;
    for (uint32_t i = 0; i < 4; ++i) {
        const uint32_t bit = 1u << i;
        const bool audible = anySolo ? ((soloMask & bit) != 0u) : ((mutedMask & bit) == 0u);
        if (!audible || gains[i] <= 0.0f) continue;
        float sl = 0.0f;
        float sr = 0.0f;
        stems[i]->readFrame(localIndex, sl, sr);
        sumL += sl * gains[i];
        sumR += sr * gains[i];
    }
    outL = sumL;
    outR = sumR;
}

void StemMmapSet::readMixedInterpolated(
    double framePos,
    const float gains[4],
    uint32_t mutedMask,
    uint32_t soloMask,
    float& outL,
    float& outR) const noexcept {
    const double localPos = framePos - static_cast<double>(windowStartFrame);
    if (localPos < 0.0 || localPos >= static_cast<double>(windowFrameCount)) {
        outL = 0.0f;
        outR = 0.0f;
        return;
    }
    float sumL = 0.0f;
    float sumR = 0.0f;
    const bool anySolo = (soloMask & 0xFu) != 0u;
    for (uint32_t i = 0; i < 4; ++i) {
        const uint32_t bit = 1u << i;
        const bool audible = anySolo ? ((soloMask & bit) != 0u) : ((mutedMask & bit) == 0u);
        if (!audible || gains[i] <= 0.0f) continue;
        float sl = 0.0f;
        float sr = 0.0f;
        stems[i]->readInterpolated(localPos, sl, sr);
        sumL += sl * gains[i];
        sumR += sr * gains[i];
    }
    outL = sumL;
    outR = sumR;
}

} // namespace mixdeck
