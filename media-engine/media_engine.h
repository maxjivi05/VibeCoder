#pragma once

#include <cstdint>
#include <functional>
#include <map>
#include <string>

struct MediaEvents {
    std::function<void(int step, int steps)> progress;
    std::function<void(int index, int count, int width, int height, int channels, const uint8_t* pixels)> frame;
    std::function<void(int rate, int channels, const float* samples, size_t frames)> sound;
    std::function<void(const std::string& line)> log;
};

using MediaOptions = std::map<std::string, std::string>;

std::string media_devices();
std::string media_generate(const MediaOptions& options, const MediaEvents& events);
