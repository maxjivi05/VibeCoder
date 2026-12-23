#include "idle_memory.h"

#include <algorithm>
#include <cinttypes>
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

#include <sys/mman.h>

#ifndef MADV_PAGEOUT
#define MADV_PAGEOUT 21
#endif

namespace {
constexpr int64_t kMinRegion = 1LL << 20;
constexpr int64_t kChunk = 8LL << 20;

struct Region {
    uintptr_t start;
    int64_t size;
};

int64_t read_kb(const char* path, const char* key) {
    FILE* f = fopen(path, "re");
    if (!f) return 0;
    char line[256];
    const size_t key_len = strlen(key);
    int64_t value = 0;
    while (fgets(line, sizeof(line), f)) {
        if (strncmp(line, key, key_len) == 0 && line[key_len] == ':') {
            sscanf(line + key_len + 1, "%" SCNd64, &value);
            break;
        }
    }
    fclose(f);
    return value * 1024;
}

int64_t swap_room() {
    const int64_t total = read_kb("/proc/meminfo", "SwapTotal");
    const int64_t available = read_kb("/proc/meminfo", "SwapFree");
    return std::max<int64_t>(0, available - total * 2 / 5);
}

std::vector<Region> anonymous_regions() {
    std::vector<Region> regions;
    FILE* f = fopen("/proc/self/maps", "re");
    if (!f) return regions;
    char line[1024];
    while (fgets(line, sizeof(line), f)) {
        uintptr_t start = 0, end = 0;
        char perms[5] = {0};
        unsigned long inode = 0;
        int name_at = 0;
        if (sscanf(line, "%" SCNxPTR "-%" SCNxPTR " %4s %*x %*s %lu %n",
                   &start, &end, perms, &inode, &name_at) < 4) continue;
        if (strcmp(perms, "rw-p") != 0 || inode != 0) continue;
        if (name_at > 0 && strstr(line + name_at, "stack")) continue;
        const auto size = (int64_t) (end - start);
        if (size >= kMinRegion) regions.push_back({start, size});
    }
    fclose(f);
    std::sort(regions.begin(), regions.end(),
              [](const Region& a, const Region& b) { return a.size > b.size; });
    return regions;
}
}

namespace idle_memory {
int64_t page_out(int64_t budget_bytes) {
    int64_t remaining = std::min(budget_bytes, swap_room());
    if (remaining < kMinRegion) return 0;
    const int64_t before = read_kb("/proc/self/status", "VmSwap");
    for (const Region& region : anonymous_regions()) {
        for (int64_t offset = 0; offset < region.size && remaining > 0; offset += kChunk) {
            const int64_t size = std::min(kChunk, region.size - offset);
            if (madvise(reinterpret_cast<void*>(region.start + offset), (size_t) size, MADV_PAGEOUT) != 0) break;
            remaining -= size;
        }
        if (remaining <= 0) break;
    }
    return std::max<int64_t>(0, read_kb("/proc/self/status", "VmSwap") - before);
}
}
