#include "media_engine.h"

#include <cstdlib>
#include <exception>
#include <sstream>
#include <vector>

#include "ggml.h"
#include "stable-diffusion.h"

namespace {
class Reader {
public:
    explicit Reader(const MediaOptions& options) : options_(options) {}

    const char* text(const char* key) const {
        const auto found = options_.find(key);
        return found == options_.end() || found->second.empty() ? nullptr : found->second.c_str();
    }

    int number(const char* key, int fallback) const {
        const char* value = text(key);
        return value ? std::atoi(value) : fallback;
    }

    float decimal(const char* key, float fallback) const {
        const char* value = text(key);
        return value ? std::strtof(value, nullptr) : fallback;
    }

    bool flag(const char* key) const { return number(key, 0) != 0; }

    std::vector<float> decimals(const char* key) const {
        std::vector<float> values;
        std::stringstream parts(text(key) ? text(key) : "");
        for (std::string part; std::getline(parts, part, ',');) values.push_back(std::strtof(part.c_str(), nullptr));
        return values;
    }

private:
    const MediaOptions& options_;
};

std::string last_error;
int sampling_steps = 0;
std::vector<float> noise_levels;
const MediaEvents* listener = nullptr;

void on_abort(const char* line) {
    if (listener) listener->log(line);
}

void on_log(sd_log_level_t level, const char* line, void* data) {
    if (level < SD_LOG_INFO) return;
    if (level == SD_LOG_ERROR) last_error = line;
    static_cast<const MediaEvents*>(data)->log(line);
}

void on_progress(int step, int steps, float, void* data) {
    if (steps == sampling_steps) static_cast<const MediaEvents*>(data)->progress(step, steps);
}

void sample(sd_ctx_t* context, const Reader& read, sd_sample_params_t& params) {
    const char* method = read.text("sampler");
    params.sample_method = method ? str_to_sample_method(method) : sd_get_default_sample_method(context);
    const char* scheduler = read.text("scheduler");
    params.scheduler = scheduler ? str_to_scheduler(scheduler) : sd_get_default_scheduler(context, params.sample_method);
    params.sample_steps = read.number("steps", params.sample_steps);
    sampling_steps = params.sample_steps;
    params.guidance.txt_cfg = read.decimal("cfg", 1.0f);
    params.flow_shift = read.decimal("shift", params.flow_shift);
    noise_levels = read.decimals("sigmas");
    if (noise_levels.empty()) return;
    params.custom_sigmas = noise_levels.data();
    params.custom_sigmas_count = static_cast<int>(noise_levels.size());
}

void send(const sd_image_t* images, int count, const MediaEvents& events) {
    for (int i = 0; i < count; ++i) {
        const sd_image_t& image = images[i];
        if (image.data) events.frame(i, count, image.width, image.height, image.channel, image.data);
    }
}
}

std::string media_devices() {
    std::vector<char> text(sd_list_devices(nullptr, 0) + 1);
    sd_list_devices(text.data(), text.size());
    return text.data();
}

namespace {
std::string create(const MediaOptions& options, const MediaEvents& events) {
    const Reader read(options);
    sd_set_log_callback(on_log, const_cast<MediaEvents*>(&events));
    sd_set_progress_callback(on_progress, const_cast<MediaEvents*>(&events));

    sd_ctx_params_t setup;
    sd_ctx_params_init(&setup);
    setup.model_path = read.text("model");
    setup.diffusion_model_path = read.text("diffusion");
    setup.llm_path = read.text("llm");
    setup.t5xxl_path = read.text("t5xxl");
    setup.vae_path = read.text("vae");
    setup.taesd_path = read.text("tae");
    setup.backend = read.text("backend");
    setup.params_backend = read.text("params_backend");
    setup.max_vram = read.text("max_vram");
    setup.n_threads = read.number("threads", sd_get_num_physical_cores());
    setup.enable_mmap = true;
    setup.flash_attn = read.flag("flash");
    setup.diffusion_flash_attn = read.flag("flash");
    setup.vae_conv_direct = read.flag("vae_direct");

    sd_ctx_t* context = new_sd_ctx(&setup);
    if (!context) return last_error.empty() ? "the model could not be loaded" : last_error;

    bool done = false;
    if (read.flag("video")) {
        sd_vid_gen_params_t params;
        sd_vid_gen_params_init(&params);
        params.prompt = read.text("prompt");
        params.negative_prompt = read.text("negative") ? read.text("negative") : "";
        params.width = read.number("width", 320);
        params.height = read.number("height", 192);
        params.video_frames = read.number("frames", 33);
        params.fps = read.number("fps", 16);
        params.seed = read.number("seed", -1);
        params.vae_tiling_params.enabled = read.flag("tiling");
        sample(context, read, params.sample_params);
        sd_image_t* frames = nullptr;
        sd_audio_t* audio = nullptr;
        int count = 0;
        done = generate_video(context, &params, &frames, &count, &audio) && count > 0;
        if (done) send(frames, count, events);
        if (frames) free_sd_images(frames, count);
        if (audio) free_sd_audio(audio);
    } else {
        sd_img_gen_params_t params;
        sd_img_gen_params_init(&params);
        params.prompt = read.text("prompt");
        params.negative_prompt = read.text("negative") ? read.text("negative") : "";
        params.width = read.number("width", 512);
        params.height = read.number("height", 512);
        params.seed = read.number("seed", -1);
        params.vae_tiling_params.enabled = read.flag("tiling");
        sample(context, read, params.sample_params);
        sd_image_t* images = nullptr;
        int count = 0;
        done = generate_image(context, &params, &images, &count) && count > 0;
        if (done) send(images, count, events);
        if (images) free_sd_images(images, count);
    }
    free_sd_ctx(context);
    return done ? "" : last_error.empty() ? "nothing was created" : last_error;
}
}

std::string media_generate(const MediaOptions& options, const MediaEvents& events) {
    last_error.clear();
    listener = &events;
    ggml_set_abort_callback(on_abort);
    try {
        return create(options, events);
    } catch (const std::exception& problem) {
        return problem.what();
    }
}
