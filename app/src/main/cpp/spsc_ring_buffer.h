#pragma once

#include <atomic>
#include <cstddef>
#include <cstring>
#include <type_traits>

namespace mixdeck {

/**
 * Lock-free single-producer single-consumer ring buffer.
 * Zero heap allocations and zero mutexes during read/write.
 */
template <typename T, size_t Capacity>
class SpscRingBuffer {
    static_assert((Capacity & (Capacity - 1)) == 0, "Capacity must be a power of 2");
    static_assert(std::is_trivially_copyable_v<T>, "T must be trivially copyable");

public:
    static constexpr size_t kMask = Capacity - 1;

    SpscRingBuffer() = default;

    size_t availableRead() const noexcept {
        const size_t head = head_.load(std::memory_order_acquire);
        const size_t tail = tail_.load(std::memory_order_relaxed);
        return head - tail;
    }

    size_t availableWrite() const noexcept {
        const size_t head = head_.load(std::memory_order_relaxed);
        const size_t tail = tail_.load(std::memory_order_acquire);
        return Capacity - (head - tail);
    }

    size_t capacity() const noexcept { return Capacity; }

    bool push(const T& item) noexcept {
        const size_t head = head_.load(std::memory_order_relaxed);
        const size_t tail = tail_.load(std::memory_order_acquire);
        if (head - tail >= Capacity) {
            return false;
        }
        buffer_[head & kMask] = item;
        head_.store(head + 1, std::memory_order_release);
        return true;
    }

    bool pop(T& outItem) noexcept {
        const size_t tail = tail_.load(std::memory_order_relaxed);
        const size_t head = head_.load(std::memory_order_acquire);
        if (head == tail) {
            return false;
        }
        outItem = buffer_[tail & kMask];
        tail_.store(tail + 1, std::memory_order_release);
        return true;
    }

    size_t write(const T* data, size_t count) noexcept {
        const size_t head = head_.load(std::memory_order_relaxed);
        const size_t tail = tail_.load(std::memory_order_acquire);
        const size_t freeSpace = Capacity - (head - tail);
        const size_t toWrite = count < freeSpace ? count : freeSpace;
        if (toWrite == 0) {
            return 0;
        }
        const size_t startIdx = head & kMask;
        const size_t firstPart = Capacity - startIdx;
        if (toWrite <= firstPart) {
            std::memcpy(&buffer_[startIdx], data, toWrite * sizeof(T));
        } else {
            std::memcpy(&buffer_[startIdx], data, firstPart * sizeof(T));
            std::memcpy(&buffer_[0], data + firstPart, (toWrite - firstPart) * sizeof(T));
        }
        head_.store(head + toWrite, std::memory_order_release);
        return toWrite;
    }

    size_t read(T* dest, size_t count) noexcept {
        const size_t tail = tail_.load(std::memory_order_relaxed);
        const size_t head = head_.load(std::memory_order_acquire);
        const size_t avail = head - tail;
        const size_t toRead = count < avail ? count : avail;
        if (toRead == 0) {
            return 0;
        }
        const size_t startIdx = tail & kMask;
        const size_t firstPart = Capacity - startIdx;
        if (toRead <= firstPart) {
            std::memcpy(dest, &buffer_[startIdx], toRead * sizeof(T));
        } else {
            std::memcpy(dest, &buffer_[startIdx], firstPart * sizeof(T));
            std::memcpy(dest + firstPart, &buffer_[0], (toRead - firstPart) * sizeof(T));
        }
        tail_.store(tail + toRead, std::memory_order_release);
        return toRead;
    }

    /** Consumer-side wait-free discard of all currently queued items. */
    void discardAllConsumer() noexcept {
        const size_t head = head_.load(std::memory_order_acquire);
        tail_.store(head, std::memory_order_release);
    }

    /** Call only when neither producer nor consumer thread is accessing the buffer. */
    void clearUnsafe() noexcept {
        head_.store(0, std::memory_order_relaxed);
        tail_.store(0, std::memory_order_relaxed);
    }

private:
    alignas(64) std::atomic<size_t> head_{0};
    alignas(64) std::atomic<size_t> tail_{0};
    T buffer_[Capacity]{};
};

} // namespace mixdeck
