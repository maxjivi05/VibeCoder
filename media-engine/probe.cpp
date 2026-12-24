#include <cstdio>
#include <fstream>

#include "media_engine.h"

int main(int argc, char** argv) {
    MediaOptions options;
    for (int i = 1; i < argc; ++i) {
        const std::string pair = argv[i];
        options[pair.substr(0, pair.find('='))] = pair.substr(pair.find('=') + 1);
    }
    MediaEvents events;
    events.progress = [](int step, int steps) { std::fprintf(stderr, "step %d of %d\n", step, steps); };
    events.log = [](const std::string& line) { std::fputs(line.c_str(), stderr); };
    events.frame = [&](int index, int, int width, int height, int channels, const uint8_t* pixels) {
        std::ofstream file(options["out"] + std::to_string(index) + ".ppm", std::ios::binary);
        file << (channels == 1 ? "P5\n" : "P6\n") << width << ' ' << height << "\n255\n";
        file.write(reinterpret_cast<const char*>(pixels), static_cast<std::streamsize>(width) * height * channels);
    };
    events.sound = [&](int rate, int channels, const float* samples, size_t frames) {
        std::ofstream file(options["out"] + ".f32", std::ios::binary);
        file.write(reinterpret_cast<const char*>(samples), static_cast<std::streamsize>(frames * channels * sizeof(float)));
        std::fprintf(stderr, "sound %d Hz, %d channels, %zu frames\n", rate, channels, frames);
    };
    std::puts(media_devices().c_str());
    const std::string problem = options.count("prompt") ? media_generate(options, events) : "";
    if (!problem.empty()) std::fprintf(stderr, "failed: %s\n", problem.c_str());
    return problem.empty() ? 0 : 1;
}
