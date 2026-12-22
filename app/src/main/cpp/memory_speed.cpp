#include "memory_speed.h"

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstddef>
#include <cstdint>
#include <memory>
#include <new>
#include <thread>
#include <vector>

namespace {
constexpr size_t kWords = 48u * 1024u * 1024u / sizeof(uint64_t);
constexpr auto kWarmUp = std::chrono::milliseconds(150);
constexpr auto kMeasure = std::chrono::milliseconds(250);
std::atomic<uint64_t> g_sink{0};

uint64_t sum(const uint64_t * data) {
    uint64_t total = 0;
    for (size_t i = 0; i < kWords; i++) total += data[i];
    return total;
}
}

namespace memory_speed {
double read_gb_per_second(int threads) {
    using clock = std::chrono::steady_clock;
    const int count = std::clamp(threads, 1, 8);
    std::vector<std::unique_ptr<uint64_t[]>> blocks;
    for (int i = 0; i < count; i++) {
        blocks.emplace_back(new (std::nothrow) uint64_t[kWords]);
        if (!blocks.back()) return 0.0;
    }
    std::vector<double> rates(count, 0.0);
    std::vector<std::thread> workers;
    for (int i = 0; i < count; i++) {
        workers.emplace_back([&, i] {
            uint64_t * data = blocks[i].get();
            std::fill(data, data + kWords, (uint64_t) i + 1);
            const auto warm = clock::now() + kWarmUp;
            while (clock::now() < warm) g_sink += sum(data);
            const auto start = clock::now();
            size_t passes = 0;
            auto now = start;
            while (now - start < kMeasure) {
                g_sink += sum(data);
                passes++;
                now = clock::now();
            }
            const double seconds = std::chrono::duration<double>(now - start).count();
            rates[i] = (double) passes * kWords * sizeof(uint64_t) / seconds / 1e9;
        });
    }
    for (auto & worker : workers) worker.join();
    double total = 0.0;
    for (double rate : rates) total += rate;
    return total;
}
}
