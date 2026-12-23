#include <jni.h>
#include <android/log.h>
#include <android/set_abort_message.h>
#include <atomic>
#include <memory>
#include <mutex>
#include <string>
#include <chrono>
#include <thread>
#include <unordered_map>
#include <vector>
#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>

#include <sys/system_properties.h>

#include "idle_memory.h"
#include "memory_speed.h"
#include "llama.h"
#include "chat_format.h"
#include "sampling.h"
#include "ggml-backend.h"
#include "mtmd.h"
#include "mtmd-helper.h"

#define TAG "LlamaJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)

namespace {
struct Checkpoint {
    int n_tokens;
    std::vector<uint8_t> state;
};

struct Session {
    llama_model*   model  = nullptr;
    llama_context* ctx    = nullptr;
    const llama_vocab* vocab = nullptr;
    llama_sampler* smpl   = nullptr;
    mtmd_context*  mctx   = nullptr;
    std::atomic<bool> cancel{false};
    std::mutex gen_mtx;
    int n_ctx = 0;
    int n_past = 0;
    std::string backend = "CPU";
    float last_pp_tps = 0.0f;
    float last_tg_tps = 0.0f;
    std::vector<llama_token> cached_tokens;
    std::vector<Checkpoint> checkpoints;
    bool needs_checkpoints = false;
    std::atomic<bool> npu_failed{false};
    std::unordered_map<std::string, std::vector<float>> media;
    std::unique_ptr<ChatFormat> chat;
    SamplingOptions sampling{};

    ~Session() {
        if (mctx)  mtmd_free(mctx);
        if (smpl)  llama_sampler_free(smpl);
        if (ctx)   llama_free(ctx);
        if (model) llama_model_free(model);
    }
};

std::mutex g_reg_mtx;
std::unordered_map<jlong, std::shared_ptr<Session>> g_sessions;

std::shared_ptr<Session> acquire(jlong h) {
    std::lock_guard<std::mutex> lk(g_reg_mtx);
    auto it = g_sessions.find(h);
    return it == g_sessions.end() ? nullptr : it->second;
}

std::string to_string(JNIEnv* env, jbyteArray bytes) {
    if (!bytes) return "";
    const jsize n = env->GetArrayLength(bytes);
    std::string out((size_t) n, '\0');
    if (n > 0) env->GetByteArrayRegion(bytes, 0, n, reinterpret_cast<jbyte*>(&out[0]));
    return out;
}

jbyteArray to_bytes(JNIEnv* env, const std::string& s) {
    jbyteArray out = env->NewByteArray((jsize) s.size());
    if (out && !s.empty()) {
        env->SetByteArrayRegion(out, 0, (jsize) s.size(), reinterpret_cast<const jbyte*>(s.data()));
    }
    return out;
}

void forget_context(Session* s) {
    llama_memory_clear(llama_get_memory(s->ctx), true);
    s->cached_tokens.clear();
    s->checkpoints.clear();
    s->n_past = 0;
}

constexpr size_t kMaxCheckpoints = 4;
constexpr size_t kMaxCheckpointBytes = 384u * 1024u * 1024u;
constexpr int64_t kReplyIntervalUs = 80000;
constexpr int kReplyMargin = 16;
constexpr int kTurnMargin = 272;
constexpr int kMinCheckpointGap = 64;

void save_checkpoint(Session* s, int n_tokens) {
    for (const auto & c : s->checkpoints) {
        if (std::abs(c.n_tokens - n_tokens) < kMinCheckpointGap / 2) return;
    }
    const size_t size = llama_state_seq_get_size_ext(s->ctx, 0, LLAMA_STATE_SEQ_FLAGS_PARTIAL_ONLY);
    if (size == 0 || size > kMaxCheckpointBytes) return;
    size_t total = size;
    for (const auto & c : s->checkpoints) total += c.state.size();
    while (!s->checkpoints.empty() && (s->checkpoints.size() >= kMaxCheckpoints || total > kMaxCheckpointBytes)) {
        const size_t oldest = s->checkpoints.size() > 1 ? 1 : 0;
        total -= s->checkpoints[oldest].state.size();
        s->checkpoints.erase(s->checkpoints.begin() + (long) oldest);
    }
    Checkpoint c{n_tokens, std::vector<uint8_t>(size)};
    if (llama_state_seq_get_data_ext(s->ctx, c.state.data(), size, 0, LLAMA_STATE_SEQ_FLAGS_PARTIAL_ONLY) == size) {
        s->checkpoints.push_back(std::move(c));
    }
}

int rewind_to(Session* s, int common) {
    llama_memory_t mem = llama_get_memory(s->ctx);
    auto & list = s->checkpoints;
    list.erase(std::remove_if(list.begin(), list.end(), [&](const Checkpoint & c) { return c.n_tokens > common; }), list.end());
    const bool extends = common == (int) s->cached_tokens.size();
    if (common > 0 && (extends || !s->needs_checkpoints || llama_memory_seq_pos_min(mem, 0) == 0) &&
        llama_memory_seq_rm(mem, 0, common, -1)) {
        return common;
    }
    const auto best = std::max_element(list.begin(), list.end(), [](const Checkpoint & a, const Checkpoint & b) {
        return a.n_tokens < b.n_tokens;
    });
    if (common > 0 && best != list.end()) {
        const int n = best->n_tokens;
        const size_t size = best->state.size();
        if (llama_state_seq_set_data_ext(s->ctx, best->state.data(), size, 0, LLAMA_STATE_SEQ_FLAGS_PARTIAL_ONLY) == size &&
            llama_memory_seq_rm(mem, 0, n, -1)) {
            return n;
        }
    }
    forget_context(s);
    return 0;
}

std::atomic<int> g_npu_failures{0};
std::mutex g_npu_error_mtx;
std::string g_npu_error;

void report_npu_error(const char* text) {
    std::lock_guard<std::mutex> lk(g_npu_error_mtx);
    if (g_npu_error.size() < 600) g_npu_error += text;
    g_npu_failures++;
}

bool decode(Session* s, llama_token* tokens, int count) {
    const int failures = g_npu_failures;
    int status = -1;
    try {
        status = llama_decode(s->ctx, llama_batch_get_one(tokens, count));
        if (s->backend != "CPU") llama_synchronize(s->ctx);
    } catch (const std::exception& e) {
        report_npu_error(e.what());
    }
    if (g_npu_failures != failures) s->npu_failed = true;
    return status == 0 && !s->npu_failed;
}

bool try_npu(Session* s) {
    std::vector<llama_token> tokens((size_t) std::min(512, s->n_ctx / 2), 1);
    if (!decode(s, tokens.data(), (int) tokens.size()) || !decode(s, tokens.data(), 1)) return false;
    const float* logits = llama_get_logits_ith(s->ctx, -1);
    const int count = llama_vocab_n_tokens(s->vocab);
    if (!logits || !std::all_of(logits, logits + count, [](float v) { return std::isfinite(v); })) {
        report_npu_error("invalid output");
        return false;
    }
    forget_context(s);
    return true;
}

size_t incomplete_utf8_tail(const std::string& s) {
    const size_t n = s.size();
    for (size_t back = 1; back <= 3 && back <= n; back++) {
        const unsigned char c = (unsigned char) s[n - back];
        if ((c & 0xC0) == 0x80) continue;
        size_t need = 0;
        if      ((c & 0x80) == 0x00) need = 1;
        else if ((c & 0xE0) == 0xC0) need = 2;
        else if ((c & 0xF0) == 0xE0) need = 3;
        else if ((c & 0xF8) == 0xF0) need = 4;
        else return 0;
        return need > back ? back : 0;
    }
    return 0;
}

bool ends_with_turn_marker(const std::string& out) {
    static const char* kMarkers[] = {
        "<|user|>", "<|system|>", "<|assistant|>", "<end_of_turn>", "<|im_end|>",
        "<|eot_id|>", "<|endoftext|>", "<turn|>", "<|turn>", "<|tool_response>",
    };
    const size_t tail_len = 24;
    const size_t from = out.size() > tail_len ? out.size() - tail_len : 0;
    for (const char* m : kMarkers) {
        if (out.find(m, from) != std::string::npos) return true;
    }
    return false;
}

std::string sample_and_stream(JNIEnv* env, Session* s, const std::string& prompt, int maxTokens, jobject cb,
                              int* n_generated = nullptr,
                              std::vector<llama_token>* cache = nullptr) {
    jclass cbClass = env->GetObjectClass(cb);
    jmethodID onToken = env->GetMethodID(cbClass, "onToken", "([B)V");
    jmethodID onReply = env->GetMethodID(cbClass, "onReply", "([BZ)V");
    jmethodID onLimit = env->GetMethodID(cbClass, "onLimit", "()V");
    env->DeleteLocalRef(cbClass);
    std::string out;
    std::string pending;
    auto emit = [&](const std::string& text) {
        jbyteArray chunk = to_bytes(env, text);
        if (chunk) {
            env->CallVoidMethod(cb, onToken, chunk);
            env->DeleteLocalRef(chunk);
        }
        if (env->ExceptionCheck()) { env->ExceptionClear(); return false; }
        return true;
    };
    std::unique_ptr<common_sampler, void (*)(common_sampler*)> guided(nullptr, common_sampler_free);
    ChatFormat* chat = s->chat && s->chat->prepared(prompt) ? s->chat.get() : nullptr;
    if (chat) {
        try {
            guided.reset(chat->start(s->sampling, maxTokens));
        } catch (const std::exception& e) {
            LOGW("tool format unavailable: %s", e.what());
        }
        if (!guided) chat = nullptr;
    }
    auto emit_reply = [&](bool partial) {
        try {
            jbyteArray reply = to_bytes(env, chat->reply(partial));
            if (reply) {
                env->CallVoidMethod(cb, onReply, reply, (jboolean) partial);
                env->DeleteLocalRef(reply);
            }
            if (env->ExceptionCheck()) env->ExceptionClear();
        } catch (const std::exception& e) {
            if (!partial) LOGW("reply not in the model's format: %s", e.what());
        }
    };
    int64_t reply_shown = 0;
    int64_t reply_cost = 0;
    llama_sampler_reset(s->smpl);
    char piece[512];
    int generated = 0;
    for (int i = 0; i < maxTokens && !s->cancel; i++) {
        llama_token tok = guided ? common_sampler_sample(guided.get(), s->ctx, -1) : llama_sampler_sample(s->smpl, s->ctx, -1);
        if (guided) common_sampler_accept(guided.get(), tok, true);
        if (llama_vocab_is_eog(s->vocab, tok)) break;
        generated++;

        int n = llama_token_to_piece(s->vocab, tok, piece, sizeof(piece), 0, true);
        if (n > 0) {
            pending.append(piece, n);
            out.append(piece, n);
            const size_t hold = incomplete_utf8_tail(pending);
            if (pending.size() > hold) {
                const std::string ready = pending.substr(0, pending.size() - hold);
                pending.erase(0, pending.size() - hold);
                if (!emit(ready)) break;
            }
        }
        if (chat && n > 0) {
            chat->append(std::string(piece, n), tok);
            if (chat->stopped()) break;
            const int64_t now = ggml_time_us();
            if (now - reply_shown > kReplyIntervalUs + 40 * reply_cost) {
                emit_reply(true);
                reply_shown = ggml_time_us();
                reply_cost = reply_shown - now;
            }
        }
        if (ends_with_turn_marker(out)) break;
        if (s->n_past >= s->n_ctx - 1) break;
        if (!decode(s, &tok, 1)) {
            forget_context(s);
            break;
        }
        s->n_past += 1;
        if (cache) cache->push_back(tok);
    }
    if (!pending.empty()) emit(pending);
    if (chat && !s->cancel) emit_reply(false);
    if (generated >= maxTokens || s->n_past >= s->n_ctx - 1) {
        env->CallVoidMethod(cb, onLimit);
        if (env->ExceptionCheck()) env->ExceptionClear();
    }
    if (n_generated) *n_generated = generated;
    return out;
}

std::atomic<bool> g_backend_ready{false};
constexpr int kOldestNpuArch = 73;

int npu_arch(ggml_backend_dev_t dev) {
    int arch = 0;
    const char* text = ggml_backend_dev_description(dev);
    if (text) sscanf(text, "Hexagon v%d", &arch);
    return arch;
}

std::vector<ggml_backend_dev_t> collect_htp_devices() {
    std::vector<ggml_backend_dev_t> devs;
    const size_t n = ggml_backend_dev_count();
    for (size_t i = 0; i < n; i++) {
        ggml_backend_dev_t dev = ggml_backend_dev_get(i);
        const char* name = ggml_backend_dev_name(dev);
        if (name && strncmp(name, "HTP", 3) == 0 && npu_arch(dev) >= kOldestNpuArch) {
            devs.push_back(dev);
            LOGI("Found NPU device: %s", name);
        }
    }
    return devs;
}

void release_npu() {
    for (size_t i = 0; i < ggml_backend_reg_count(); i++) {
        ggml_backend_reg_t reg = ggml_backend_reg_get(i);
        auto release = (void (*)(ggml_backend_reg_t))
            ggml_backend_reg_get_proc_address(reg, "ggml_backend_hexagon_release_sessions");
        if (release) release(reg);
    }
}

constexpr int kLargeModelSessionArch = 81;

int session_count(ggml_backend_dev_t dev, int wanted) {
    return npu_arch(dev) >= kLargeModelSessionArch ? 1 : wanted;
}

struct LoadOptions {
    int n_ctx;
    int n_htp;
    int npu_layers;
    bool flash_attn;
    bool paged;
    SamplingOptions sampling;
};

void add_samplers(Session* s, const SamplingOptions& o) {
    s->smpl = llama_sampler_chain_init(llama_sampler_chain_default_params());
    llama_sampler_chain_add(s->smpl, llama_sampler_init_penalties(llama_vocab_n_tokens(s->vocab), 64, 1.05f, 0.0f, 0.0f));
    if (o.temp <= 0.0f) {
        llama_sampler_chain_add(s->smpl, llama_sampler_init_greedy());
        return;
    }
    if (o.top_k > 0) llama_sampler_chain_add(s->smpl, llama_sampler_init_top_k(o.top_k));
    llama_sampler_chain_add(s->smpl, llama_sampler_init_top_p(o.top_p, 1));
    llama_sampler_chain_add(s->smpl, llama_sampler_init_temp(o.temp));
    llama_sampler_chain_add(s->smpl, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));
}

std::shared_ptr<Session> load_session(const std::string& path, const LoadOptions& o,
                                      const std::vector<ggml_backend_dev_t>& htp) {
    auto s = std::make_shared<Session>();
    const bool npu = !htp.empty();
    s->backend = !npu ? "CPU" : o.npu_layers < 0 ? "NPU" : "NPU + CPU";

    std::vector<ggml_backend_dev_t> devices(htp);
    if (npu) devices.resize((size_t) std::max(1, std::min(session_count(htp[0], o.n_htp), (int) htp.size())));
    devices.push_back(nullptr);

    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = npu ? o.npu_layers : 0;
    mparams.devices = devices.data();
    if (o.paged) mparams.use_extra_bufts = false;
    if (!npu) mparams.load_mode = o.paged ? LLAMA_LOAD_MODE_MMAP : LLAMA_LOAD_MODE_NONE;
    s->model = llama_model_load_from_file(path.c_str(), mparams);
    if (!s->model) {
        LOGW("model load failed on %s", s->backend.c_str());
        return nullptr;
    }
    s->vocab = llama_model_get_vocab(s->model);

    const int cores = std::max(1, (int) std::thread::hardware_concurrency());
    int n_decode = npu ? std::min(4, cores) : std::max(1, std::min(6, cores - 2));
    int n_prefill = std::min(6, cores);
    char prop[PROP_VALUE_MAX] = {0};
    if (__system_property_get("debug.llama.nthreads", prop) > 0) {
        const int v = atoi(prop);
        if (v >= 1 && v <= 16) { n_decode = v; n_prefill = v; }
    }

    llama_context_params cparams = llama_context_default_params();
    const int trained = llama_model_n_ctx_train(s->model);
    cparams.n_ctx = (uint32_t) (trained > 0 ? std::min(o.n_ctx, trained) : o.n_ctx);
    cparams.n_batch = 512;
    cparams.n_ubatch = 512;
    cparams.n_threads = n_decode;
    cparams.n_threads_batch = n_prefill;
    cparams.flash_attn_type = o.flash_attn ? LLAMA_FLASH_ATTN_TYPE_ENABLED
                                           : LLAMA_FLASH_ATTN_TYPE_AUTO;
    ggml_type kv_type = GGML_TYPE_Q8_0;
    if (__system_property_get("debug.llama.kvtype", prop) > 0 && strcmp(prop, "f16") == 0) {
        kv_type = GGML_TYPE_F16;
    }
    cparams.type_k = kv_type;
    cparams.type_v = kv_type;
    s->ctx = llama_init_from_model(s->model, cparams);
    if (!s->ctx) {
        LOGW("context init failed on %s", s->backend.c_str());
        return nullptr;
    }
    s->n_ctx = (int) llama_n_ctx(s->ctx);
    s->needs_checkpoints = llama_model_is_recurrent(s->model) || llama_model_is_hybrid(s->model) || llama_model_n_swa(s->model) > 0;
    llama_set_abort_callback(s->ctx, [](void* data) {
        return static_cast<Session*>(data)->cancel.load();
    }, s.get());
    add_samplers(s.get(), o.sampling);
    s->sampling = o.sampling;
    s->chat = ChatFormat::create(s->model);
    LOGI("model loaded on %s (n_ctx=%d, threads=%d/%d, htp=%d)", s->backend.c_str(), s->n_ctx,
         n_decode, n_prefill, (int) devices.size() - 1);
    return s;
}
}

int32_t eval_media_prompt(Session* s, const mtmd_input_chunks* chunks, llama_pos* n_past) {
    const size_t count = mtmd_input_chunks_size(chunks);
    std::unordered_map<std::string, std::vector<float>> used;
    int32_t status = 0;
    for (size_t i = 0; i < count && status == 0 && !s->cancel; i++) {
        const mtmd_input_chunk* chunk = mtmd_input_chunks_get(chunks, i);
        if (mtmd_input_chunk_get_type(chunk) == MTMD_INPUT_CHUNK_TYPE_TEXT) {
            status = mtmd_helper_eval_chunk_single(s->mctx, s->ctx, chunk, *n_past, 0, 512, i + 1 == count, n_past);
            continue;
        }
        const size_t tokens = mtmd_input_chunk_get_n_tokens(chunk);
        const char* id = mtmd_input_chunk_get_id(chunk);
        const std::string key = std::string(id ? id : "") + ":" + std::to_string(tokens) + ":" + std::to_string(used.size());
        auto known = s->media.find(key);
        if (known != s->media.end() && id && *id) {
            used[key] = std::move(known->second);
        } else {
            const int64_t start = ggml_time_us();
            status = mtmd_encode_chunk(s->mctx, chunk);
            if (status != 0) break;
            const float* values = mtmd_get_output_embd(s->mctx);
            used[key].assign(values, values + tokens * (size_t) llama_model_n_embd_inp(s->model));
            LOGI("media encoded in %.1f s (%zu tok)", (double) (ggml_time_us() - start) / 1e6, tokens);
        }
        status = mtmd_helper_decode_image_chunk(s->mctx, s->ctx, chunk, used[key].data(), *n_past, 0, 512, n_past, nullptr, nullptr);
    }
    s->media = std::move(used);
    return s->cancel && status == 0 ? 2 : status;
}

extern "C" {
JNIEXPORT void JNICALL
Java_com_coding_assistant_ai_LlamaEngine_nativeInit(
        JNIEnv* env, jobject, jstring jHexLibDir, jint ndev) {
    const char* dir = env->GetStringUTFChars(jHexLibDir, nullptr);
    setenv("ADSP_LIBRARY_PATH", dir, 1);
    setenv("GGML_HEXAGON_LIBHTP_DIR", dir, 1);
    char prop[PROP_VALUE_MAX] = {0};
    int use_ndev = (int) ndev;
    if (__system_property_get("debug.hex.ndev", prop) > 0) {
        int v = atoi(prop); if (v >= 1 && v <= 4) use_ndev = v;
    }
    char nd[8]; snprintf(nd, sizeof(nd), "%d", use_ndev);
    setenv("GGML_HEXAGON_DEVICES", nd, 1);

    bool oppoll = false;
    if (__system_property_get("debug.hex.oppoll", prop) > 0) oppoll = atoi(prop) != 0;
    if (oppoll) setenv("GGML_HEXAGON_OPPOLL", "1", 1);

    if (__system_property_get("debug.hex.verbose", prop) > 0 && atoi(prop) != 0)
        setenv("GGML_HEXAGON_VERBOSE", "1", 1);
    if (__system_property_get("debug.hex.profile", prop) > 0 && atoi(prop) != 0)
        setenv("GGML_HEXAGON_PROFILE", "1", 1);
    env->ReleaseStringUTFChars(jHexLibDir, dir);

    if (g_backend_ready.exchange(true)) {
        LOGI("llama backend already initialized — skipping re-init");
        return;
    }

    llama_log_set([](ggml_log_level level, const char* text, void*) {
        bool hex = text && strstr(text, "hex") != nullptr;
        if (hex && level == GGML_LOG_LEVEL_ERROR) report_npu_error(text);
        if (level >= GGML_LOG_LEVEL_WARN || hex)
            __android_log_print(ANDROID_LOG_INFO, hex ? "ggml-hex" : "llama", "%s", text);
    }, nullptr);
    ggml_set_abort_callback([](const char* text) { android_set_abort_message(text); });
    llama_backend_init();
    LOGI("llama backend initialized (NDEV=%d)", use_ndev);
}

JNIEXPORT jlong JNICALL
Java_com_coding_assistant_ai_LlamaEngine_nativeLoadModel(
        JNIEnv* env, jobject, jbyteArray jPath, jint nCtx, jboolean allowNpu,
        jboolean flashAttn, jboolean paged, jfloat temp, jfloat topP, jint topK, jint nUseDevices,
        jint npuLayers) {
    const std::string path = to_string(env, jPath);
    const LoadOptions options{(int) nCtx, (int) nUseDevices, (int) npuLayers, (bool) flashAttn, (bool) paged,
                              {temp, topP, (int) topK}};

    std::shared_ptr<Session> s;
    if (allowNpu) {
        const auto htp = collect_htp_devices();
        {
            std::lock_guard<std::mutex> lk(g_npu_error_mtx);
            if (!htp.empty()) g_npu_error.clear();
        }
        if (!htp.empty()) s = load_session(path, options, htp);
        if (s && !try_npu(s.get())) {
            LOGW("the NPU could not run the model, using the CPU");
            s.reset();
        }
    }
    if (!s) {
        release_npu();
        s = load_session(path, options, {});
    }
    if (!s) return 0;

    const jlong handle = reinterpret_cast<jlong>(s.get());
    std::lock_guard<std::mutex> lk(g_reg_mtx);
    g_sessions[handle] = s;
    return handle;
}

JNIEXPORT jbyteArray JNICALL
Java_com_coding_assistant_ai_LlamaEngine_nativeNpuError(JNIEnv* env, jobject) {
    std::lock_guard<std::mutex> lk(g_npu_error_mtx);
    return to_bytes(env, g_npu_error);
}

JNIEXPORT jboolean JNICALL
Java_com_coding_assistant_ai_LlamaEngine_nativeNpuFailed(JNIEnv*, jobject, jlong h) {
    auto s = acquire(h);
    return (jboolean) (s && s->npu_failed);
}

JNIEXPORT jint JNICALL
Java_com_coding_assistant_ai_LlamaEngine_nativeNpuDeviceCount(JNIEnv*, jobject) {
    return (jint) collect_htp_devices().size();
}

JNIEXPORT jlong JNICALL
Java_com_coding_assistant_ai_LlamaEngine_nativePageOut(JNIEnv*, jobject, jlong budgetBytes) {
    return (jlong) idle_memory::page_out((int64_t) budgetBytes);
}

JNIEXPORT jdouble JNICALL
Java_com_coding_assistant_ai_LlamaEngine_nativeMemorySpeed(JNIEnv*, jobject, jint threads) {
    return memory_speed::read_gb_per_second((int) threads);
}

JNIEXPORT jint JNICALL
Java_com_coding_assistant_ai_LlamaEngine_nativeContextSize(JNIEnv*, jobject, jlong h) {
    auto s = acquire(h);
    return s ? (jint) s->n_ctx : 0;
}

JNIEXPORT jstring JNICALL
Java_com_coding_assistant_ai_LlamaEngine_nativeArchitecture(JNIEnv* env, jobject, jlong h) {
    auto s = acquire(h);
    char buf[64] = {0};
    if (s && s->model) llama_model_meta_val_str(s->model, "general.architecture", buf, sizeof(buf));
    return env->NewStringUTF(buf);
}

JNIEXPORT jfloat JNICALL
Java_com_coding_assistant_ai_LlamaEngine_nativeDecodeTps(JNIEnv*, jobject, jlong h) {
    auto s = acquire(h);
    return s ? s->last_tg_tps : 0.0f;
}

JNIEXPORT jfloat JNICALL
Java_com_coding_assistant_ai_LlamaEngine_nativePrefillTps(JNIEnv*, jobject, jlong h) {
    auto s = acquire(h);
    return s ? s->last_pp_tps : 0.0f;
}

JNIEXPORT jstring JNICALL
Java_com_coding_assistant_ai_LlamaEngine_nativeBackend(JNIEnv* env, jobject, jlong h) {
    auto s = acquire(h);
    return env->NewStringUTF(s ? s->backend.c_str() : "CPU");
}

JNIEXPORT void JNICALL
Java_com_coding_assistant_ai_LlamaEngine_nativeArm(JNIEnv*, jobject, jlong h) {
    auto s = acquire(h);
    if (s) s->cancel = false;
}

JNIEXPORT void JNICALL
Java_com_coding_assistant_ai_LlamaEngine_nativeCancel(JNIEnv*, jobject, jlong h) {
    auto s = acquire(h);
    if (s) s->cancel = true;
}

JNIEXPORT jint JNICALL
Java_com_coding_assistant_ai_LlamaEngine_nativeCountTokens(
        JNIEnv* env, jobject, jlong h, jbyteArray jText) {
    auto s = acquire(h);
    if (!s || !s->vocab || !jText) return 0;
    const std::string text = to_string(env, jText);
    const int n = -llama_tokenize(s->vocab, text.data(), (int) text.size(), nullptr, 0, false, true);
    return n < 0 ? 0 : n;
}

JNIEXPORT jboolean JNICALL
Java_com_coding_assistant_ai_LlamaEngine_nativeSupportsTools(JNIEnv*, jobject, jlong h) {
    auto s = acquire(h);
    return s && s->chat && s->chat->supports_tools() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jbyteArray JNICALL
Java_com_coding_assistant_ai_LlamaEngine_nativePrepareChat(
        JNIEnv* env, jobject, jlong h, jbyteArray jMessages, jbyteArray jTools, jboolean think) {
    auto s = acquire(h);
    if (!s || !s->chat) return to_bytes(env, "");
    std::lock_guard<std::mutex> gen_lock(s->gen_mtx);
    try {
        return to_bytes(env, s->chat->prepare(to_string(env, jMessages), to_string(env, jTools), think));
    } catch (const std::exception& e) {
        LOGW("chat template failed: %s", e.what());
        return to_bytes(env, "");
    }
}

JNIEXPORT jbyteArray JNICALL
Java_com_coding_assistant_ai_LlamaEngine_nativeApplyChatTemplate(
        JNIEnv* env, jobject, jlong h, jobjectArray jRoles, jobjectArray jContents,
        jboolean addAssistant) {
    auto s = acquire(h);
    if (!s || !s->model) return to_bytes(env, "");
    const char* tmpl = llama_model_chat_template(s->model, nullptr);
    if (!tmpl) return to_bytes(env, "");

    const int n = env->GetArrayLength(jRoles);
    if (n != env->GetArrayLength(jContents)) return to_bytes(env, "");

    std::vector<std::string> roles(n), contents(n);
    std::vector<llama_chat_message> msgs(n);
    size_t total = 0;
    for (int i = 0; i < n; i++) {
        auto role = (jbyteArray) env->GetObjectArrayElement(jRoles, i);
        auto content = (jbyteArray) env->GetObjectArrayElement(jContents, i);
        roles[i] = to_string(env, role);
        contents[i] = to_string(env, content);
        env->DeleteLocalRef(role);
        env->DeleteLocalRef(content);
        msgs[i] = {roles[i].c_str(), contents[i].c_str()};
        total += roles[i].size() + contents[i].size();
    }

    std::vector<char> buf(total * 2 + 1024);
    int32_t written = llama_chat_apply_template(tmpl, msgs.data(), (size_t) n, (bool) addAssistant,
                                                buf.data(), (int32_t) buf.size());
    if (written > (int32_t) buf.size()) {
        buf.resize(written + 1);
        written = llama_chat_apply_template(tmpl, msgs.data(), (size_t) n, (bool) addAssistant,
                                            buf.data(), (int32_t) buf.size());
    }
    return to_bytes(env, written < 0 ? std::string() : std::string(buf.data(), written));
}

JNIEXPORT jbyteArray JNICALL
Java_com_coding_assistant_ai_LlamaEngine_nativeGenerate(
        JNIEnv* env, jobject, jlong h, jbyteArray jPrompt, jint maxTokens, jint nKeepHead, jobject cb) {
    auto sp = acquire(h);
    if (!sp || !sp->ctx) return to_bytes(env, "");
    Session* s = sp.get();
    std::lock_guard<std::mutex> gen_lock(s->gen_mtx);
    if (s->cancel) return to_bytes(env, "");
    const std::string promptStr = to_string(env, jPrompt);

    int n_prompt = -llama_tokenize(s->vocab, promptStr.c_str(), (int) promptStr.size(),
                                   nullptr, 0, true, true);
    if (n_prompt <= 0) return to_bytes(env, "");
    std::vector<llama_token> tokens(n_prompt);
    if (llama_tokenize(s->vocab, promptStr.c_str(), (int) promptStr.size(),
                       tokens.data(), (int) tokens.size(), true, true) < 0) {
        return to_bytes(env, "");
    }

    int max_prompt = s->n_ctx - (int) maxTokens - 4;
    if (max_prompt < 64) max_prompt = 64;
    bool trimmed = false;
    if ((int) tokens.size() > max_prompt) {
        int keep_head = (int) nKeepHead;
        if (keep_head < 0) keep_head = 0;
        if (keep_head > max_prompt / 2) keep_head = max_prompt / 2;
        const int keep_tail = max_prompt - keep_head;
        LOGW("prompt %d tok > budget %d — dropping middle (keep head %d, tail %d)",
             (int) tokens.size(), max_prompt, keep_head, keep_tail);
        tokens.erase(tokens.begin() + keep_head, tokens.end() - keep_tail);
        trimmed = true;
    }
    const int n_tok = (int) tokens.size();

    int common = 0;
    const int lim = std::min((int) s->cached_tokens.size(), n_tok - 1);
    while (common < lim && s->cached_tokens[common] == tokens[common]) common++;
    const int n_keep = rewind_to(s, common);
    s->n_past = n_keep;

    std::vector<int> marks;
    if (s->needs_checkpoints) marks = {(int) nKeepHead, n_tok - kTurnMargin, n_tok - kReplyMargin};

    const int n_batch = 512;
    const int64_t t_start = ggml_time_us();
    for (int i = n_keep; i < n_tok && !s->cancel;) {
        int end = std::min(i + n_batch, n_tok);
        for (int mark : marks) {
            if (mark > i && mark < end) end = mark;
        }
        if (!decode(s, tokens.data() + i, end - i)) {
            LOGW("prompt decode failed at %d/%d", i, n_tok);
            forget_context(s);
            return to_bytes(env, "");
        }
        i = end;
        s->n_past = end;
        if (end >= kMinCheckpointGap && std::find(marks.begin(), marks.end(), end) != marks.end()) save_checkpoint(s, end);
    }
    const int64_t t_prefill = ggml_time_us();
    const int n_prefilled = n_tok - n_keep;

    if (s->cancel) { forget_context(s); return to_bytes(env, ""); }
    s->cached_tokens = tokens;

    int n_gen = 0;
    std::string out = sample_and_stream(env, s, promptStr, (int) maxTokens, cb, &n_gen, &s->cached_tokens);
    const int64_t t_end = ggml_time_us();

    const double pp_tps = (t_prefill > t_start && n_prefilled > 0)
        ? n_prefilled * 1e6 / (t_prefill - t_start) : 0.0;
    const double tg_tps = (t_end > t_prefill && n_gen > 0) ? n_gen * 1e6 / (t_end - t_prefill) : 0.0;
    s->last_pp_tps = (float) pp_tps;
    s->last_tg_tps = (float) tg_tps;
    LOGI("perf[%s]: prefill %.1f t/s (%d/%d tok, %d cached%s), decode %.1f t/s (%d tok)",
         s->backend.c_str(), pp_tps, n_prefilled, n_tok, n_keep, trimmed ? ", TRIMMED" : "",
         tg_tps, n_gen);
    return to_bytes(env, out);
}

JNIEXPORT jboolean JNICALL
Java_com_coding_assistant_ai_LlamaEngine_nativeInitMtmd(
        JNIEnv* env, jobject, jlong h, jstring jMmproj) {
    auto s = acquire(h);
    if (!s || !s->model) return JNI_FALSE;
    if (s->mctx) return JNI_TRUE;

    const char* mm = env->GetStringUTFChars(jMmproj, nullptr);
    auto p = mtmd_context_params_default();
    p.use_gpu         = s->backend != "CPU";
    p.print_timings   = false;
    p.n_threads       = 6;
    p.media_marker    = mtmd_default_marker();
    p.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_AUTO;
    p.warmup          = false;
    s->mctx = mtmd_init_from_file(mm, s->model, p);
    if (!s->mctx && p.use_gpu) {
        p.use_gpu = false;
        s->mctx = mtmd_init_from_file(mm, s->model, p);
    }
    env->ReleaseStringUTFChars(jMmproj, mm);

    if (!s->mctx) { LOGW("mtmd init failed"); return JNI_FALSE; }
    LOGI("mtmd ready on %s (vision=%d, audio=%d)", p.use_gpu ? "NPU" : "CPU",
         (int) mtmd_support_vision(s->mctx), (int) mtmd_support_audio(s->mctx));
    return JNI_TRUE;
}

JNIEXPORT jbyteArray JNICALL
Java_com_coding_assistant_ai_LlamaEngine_nativeGenerateMultimodal(
        JNIEnv* env, jobject, jlong h, jbyteArray jPrompt, jobjectArray jPaths,
        jint maxTokens, jobject cb, jobjectArray jErr) {
    auto setErr = [&](const char* msg) {
        if (jErr && env->GetArrayLength(jErr) > 0) {
            jstring js = env->NewStringUTF(msg);
            env->SetObjectArrayElement(jErr, 0, js);
            env->DeleteLocalRef(js);
        }
    };
    auto sp = acquire(h);
    if (!sp || !sp->ctx) { setErr("engine not initialized"); return to_bytes(env, ""); }
    Session* s = sp.get();
    if (!s->mctx)      { setErr("multimodal projector not loaded"); return to_bytes(env, ""); }
    std::lock_guard<std::mutex> gen_lock(s->gen_mtx);
    if (s->cancel) return to_bytes(env, "");
    const std::string promptStr = to_string(env, jPrompt);

    std::vector<mtmd_bitmap*> owned;
    std::vector<const mtmd_bitmap*> bmps;
    const int nPaths = jPaths ? env->GetArrayLength(jPaths) : 0;
    int nFailed = 0;
    for (int i = 0; i < nPaths; i++) {
        jstring js = (jstring) env->GetObjectArrayElement(jPaths, i);
        const char* p = env->GetStringUTFChars(js, nullptr);
        auto w = mtmd_helper_bitmap_init_from_file(s->mctx, p, false, mtmd_helper_init_opt_default());
        LOGI("load media #%d '%s' -> %s", i, p, w.bitmap ? "ok" : "FAIL");
        env->ReleaseStringUTFChars(js, p);
        env->DeleteLocalRef(js);
        if (w.bitmap) { owned.push_back(w.bitmap); bmps.push_back(w.bitmap); }
        else nFailed++;
    }
    if (nFailed > 0) {
        for (auto* b : owned) mtmd_bitmap_free(b);
        setErr("could not load the attached image/audio file (it may have been deleted)");
        return to_bytes(env, "");
    }

    mtmd_input_text txt{};
    txt.text          = promptStr.c_str();
    txt.text_len      = promptStr.size();
    txt.add_special   = true;
    txt.parse_special = true;

    mtmd_input_chunks* chunks = mtmd_input_chunks_init();
    int32_t rc = mtmd_tokenize(s->mctx, chunks, &txt, bmps.data(), bmps.size());
    if (rc != 0) {
        LOGW("mtmd_tokenize failed rc=%d (bitmaps=%zu)", rc, bmps.size());
        mtmd_input_chunks_free(chunks);
        for (auto* b : owned) mtmd_bitmap_free(b);
        setErr("failed to encode the attached media for this model");
        return to_bytes(env, "");
    }

    forget_context(s);
    llama_pos new_n_past = 0;
    const int failures = g_npu_failures;
    const int64_t t_start = ggml_time_us();
    int32_t er = -1;
    try {
        er = eval_media_prompt(s, chunks, &new_n_past);
        llama_synchronize(s->ctx);
    } catch (const std::exception& e) {
        report_npu_error(e.what());
    }
    if (s->backend != "CPU" && g_npu_failures != failures) {
        s->npu_failed = true;
        er = -1;
    }
    const int64_t t_prefill = ggml_time_us();
    s->n_past = (int) new_n_past;
    mtmd_input_chunks_free(chunks);
    for (auto* b : owned) mtmd_bitmap_free(b);
    if (er != 0) {
        LOGW("mtmd_helper_eval_chunks failed er=%d", er);
        forget_context(s);
        if (s->cancel) return to_bytes(env, "");
        setErr("failed to evaluate the attached media");
        return to_bytes(env, "");
    }

    int n_gen = 0;
    std::string out = sample_and_stream(env, s, promptStr, (int) maxTokens, cb, &n_gen);
    const int64_t t_end = ggml_time_us();
    s->last_pp_tps = t_prefill > t_start ? (float) (new_n_past * 1e6 / (double) (t_prefill - t_start)) : 0.0f;
    s->last_tg_tps = t_end > t_prefill && n_gen > 0 ? (float) (n_gen * 1e6 / (double) (t_end - t_prefill)) : 0.0f;
    LOGI("mm generate done: %d tok, prompt %.1f s, decode %.1f t/s (n_past=%d)", n_gen,
         (double) (t_prefill - t_start) / 1e6, s->last_tg_tps, s->n_past);
    return to_bytes(env, out);
}

JNIEXPORT void JNICALL
Java_com_coding_assistant_ai_LlamaEngine_nativeFree(JNIEnv*, jobject, jlong h, jboolean powerDown) {
    std::shared_ptr<Session> s;
    {
        std::lock_guard<std::mutex> lk(g_reg_mtx);
        auto it = g_sessions.find(h);
        if (it != g_sessions.end()) {
            s = it->second;
            g_sessions.erase(it);
        }
    }
    if (s) {
        s->cancel = true;
        {
            std::lock_guard<std::mutex> gen_lock(s->gen_mtx);
        }
        while (s.use_count() > 1) std::this_thread::sleep_for(std::chrono::milliseconds(1));
        s.reset();
    }
    if (powerDown && g_backend_ready) release_npu();
}
}
