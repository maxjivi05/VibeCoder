#include <algorithm>
#include <cstdlib>
#include <memory>
#include <thread>

#include "audiocpp.h"
#include "media_engine.h"

namespace {
template <typename T>
using Owned = std::unique_ptr<T, void (*)(T*)>;

std::string problem(const char* fallback) {
    const char* detail = audiocpp_last_error();
    return detail && *detail ? detail : fallback;
}

void on_log(audiocpp_log_level level, const char* text, void* data) {
    if (level >= AUDIOCPP_LOG_LEVEL_WARN) static_cast<const MediaEvents*>(data)->log(text);
}
}

std::string media_devices() {
    return "CPU";
}

std::string media_generate(const MediaOptions& options, const MediaEvents& events) {
    const auto read = [&](const char* key) {
        const auto found = options.find(key);
        return found == options.end() ? std::string() : found->second;
    };
    audiocpp_log_set(on_log, const_cast<MediaEvents*>(&events));

    audiocpp_registry* registry_raw = nullptr;
    if (audiocpp_registry_create(nullptr, &registry_raw) != AUDIOCPP_OK) return problem("the audio engine did not start");
    const Owned<audiocpp_registry> registry(registry_raw, audiocpp_registry_free);

    const std::string family = read("family");
    audiocpp_model_config config{family.c_str(), nullptr, nullptr, nullptr};
    audiocpp_model* model_raw = nullptr;
    if (audiocpp_model_load(registry.get(), read("model").c_str(), &config, nullptr, &model_raw) != AUDIOCPP_OK) return problem("the model could not be loaded");
    const Owned<audiocpp_model> model(model_raw, audiocpp_model_free);

    const int cores = static_cast<int>(std::thread::hardware_concurrency());
    const std::string threads = read("threads");
    const audiocpp_backend_config backend{"cpu", 0, threads.empty() ? std::clamp(cores - 2, 1, 6) : std::atoi(threads.c_str())};
    audiocpp_session* session_raw = nullptr;
    if (audiocpp_session_create(model.get(), read("task").c_str(), "offline", &backend, nullptr, &session_raw) != AUDIOCPP_OK) return problem("the model could not be started");
    const Owned<audiocpp_session> session(session_raw, audiocpp_session_free);

    const Owned<audiocpp_request> request(audiocpp_request_create(), audiocpp_request_free);
    const std::string language = read("language");
    audiocpp_request_set_text(request.get(), read("prompt").c_str(), language.empty() ? nullptr : language.c_str());
    if (const std::string voice = read("voice"); !voice.empty()) audiocpp_request_set_voice_id(request.get(), voice.c_str());
    for (const auto& [key, value] : options) {
        if (key.rfind("request.", 0) != 0) continue;
        if (audiocpp_request_set_option(request.get(), key.c_str() + 8, value.c_str()) != AUDIOCPP_OK) return problem("an option was refused");
    }
    if (audiocpp_session_prepare(session.get(), request.get()) != AUDIOCPP_OK) return problem("the request was refused");

    audiocpp_result* result_raw = nullptr;
    if (audiocpp_session_run(session.get(), request.get(), &result_raw) != AUDIOCPP_OK) return problem("the audio could not be created");
    const Owned<audiocpp_result> result(result_raw, audiocpp_result_free);

    const float* samples = nullptr;
    size_t frames = 0;
    int rate = 0;
    int channels = 0;
    if (audiocpp_result_audio(result.get(), &samples, &frames, &rate, &channels) != AUDIOCPP_OK || frames == 0) return problem("nothing was created");
    events.sound(rate, channels, samples, frames);
    return "";
}
