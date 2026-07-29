#include <jni.h>
#include <android/log.h>
#include <atomic>
#include <memory>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>
#include <algorithm>
#include <cstdlib>
#include <cstring>

#include <sys/system_properties.h>

#include "llama.h"
#include "ggml-backend.h"
#include "mtmd.h"
#include "mtmd-helper.h"

#define TAG "LlamaJNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)

namespace {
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
        "<|eot_id|>", "<|endoftext|>",
    };
    const size_t tail_len = 24;
    const size_t from = out.size() > tail_len ? out.size() - tail_len : 0;
    for (const char* m : kMarkers) {
        if (out.find(m, from) != std::string::npos) return true;
    }
    return false;
}

std::string sample_and_stream(JNIEnv* env, Session* s, int maxTokens, jobject cb,
                              int* n_generated = nullptr,
                              std::vector<llama_token>* cache = nullptr) {
    jclass cbClass = env->GetObjectClass(cb);
    jmethodID onToken = env->GetMethodID(cbClass, "onToken", "(Ljava/lang/String;)V");
    env->DeleteLocalRef(cbClass);
    std::string out;
    std::string pending;
    char piece[512];
    int generated = 0;
    for (int i = 0; i < maxTokens && !s->cancel; i++) {
        llama_token tok = llama_sampler_sample(s->smpl, s->ctx, -1);
        if (llama_vocab_is_eog(s->vocab, tok)) break;
        generated++;

        int n = llama_token_to_piece(s->vocab, tok, piece, sizeof(piece), 0, true);
        if (n > 0) {
            pending.append(piece, n);
            out.append(piece, n);
            const size_t hold = incomplete_utf8_tail(pending);
            if (pending.size() > hold) {
                std::string emit = pending.substr(0, pending.size() - hold);
                pending.erase(0, pending.size() - hold);
                jstring jp = env->NewStringUTF(emit.c_str());
                env->CallVoidMethod(cb, onToken, jp);
                env->DeleteLocalRef(jp);
                if (env->ExceptionCheck()) { env->ExceptionClear(); break; }
            }
        }
        if (ends_with_turn_marker(out)) break;
        if (s->n_past >= s->n_ctx - 1) break;
        llama_batch nb = llama_batch_get_one(&tok, 1);
        if (llama_decode(s->ctx, nb) != 0) break;
        s->n_past += 1;
        if (cache) cache->push_back(tok);
    }
    if (!pending.empty()) {
        jstring jp = env->NewStringUTF(pending.c_str());
        env->CallVoidMethod(cb, onToken, jp);
        env->DeleteLocalRef(jp);
        if (env->ExceptionCheck()) env->ExceptionClear();
    }
    if (n_generated) *n_generated = generated;
    return out;
}

std::atomic<bool> g_backend_ready{false};

std::vector<ggml_backend_dev_t> collect_htp_devices(std::string& backend_name) {
    std::vector<ggml_backend_dev_t> devs;
    const size_t n = ggml_backend_dev_count();
    for (size_t i = 0; i < n; i++) {
        ggml_backend_dev_t dev = ggml_backend_dev_get(i);
        const char* name = ggml_backend_dev_name(dev);
        if (name && strncmp(name, "HTP", 3) == 0) {
            devs.push_back(dev);
            LOGI("Found NPU device: %s", name);
        }
    }
    backend_name = devs.empty() ? "CPU" : "NPU";
    return devs;
}
}

extern "C" {
JNIEXPORT void JNICALL
Java_com_coding_assistant_ai_LlamaEngine_nativeInit(
        JNIEnv* env, jobject, jstring jHexLibDir, jint ndev) {
    const char* dir = env->GetStringUTFChars(jHexLibDir, nullptr);
    setenv("ADSP_LIBRARY_PATH", dir, 1);
    char prop[PROP_VALUE_MAX] = {0};
    int use_ndev = (int) ndev;
    if (__system_property_get("debug.hex.ndev", prop) > 0) {
        int v = atoi(prop); if (v >= 1 && v <= 4) use_ndev = v;
    }
    char nd[8]; snprintf(nd, sizeof(nd), "%d", use_ndev);
    setenv("GGML_HEXAGON_NDEV", nd, 1);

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
        if (level >= GGML_LOG_LEVEL_WARN || hex)
            __android_log_print(ANDROID_LOG_INFO, hex ? "ggml-hex" : "llama", "%s", text);
    }, nullptr);
    llama_backend_init();
    LOGI("llama backend initialized (NDEV=%d)", use_ndev);
}

JNIEXPORT jlong JNICALL
Java_com_coding_assistant_ai_LlamaEngine_nativeLoadModel(
        JNIEnv* env, jobject, jstring jPath, jint nCtx, jint nGpuLayers,
        jboolean flashAttn, jfloat temp, jfloat topP, jint topK, jint nUseDevices) {
    const char* path = env->GetStringUTFChars(jPath, nullptr);

    auto s = std::make_shared<Session>();
    std::string backend_name;
    auto htp = collect_htp_devices(backend_name);
    s->backend = backend_name;

    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = (int) nGpuLayers;
    std::vector<ggml_backend_dev_t> devlist;
    if (!htp.empty()) {
        int use = (int) nUseDevices;
        if (use < 1) use = 1;
        if (use > (int) htp.size()) use = (int) htp.size();
        devlist.assign(htp.begin(), htp.begin() + use);
        devlist.push_back(nullptr);
        mparams.devices = devlist.data();
        LOGI("using %d of %d HTP sessions", use, (int) htp.size());
    }

    s->model = llama_model_load_from_file(path, mparams);
    env->ReleaseStringUTFChars(jPath, path);
    if (!s->model) {
        LOGW("model load failed");
        return 0;
    }
    s->vocab = llama_model_get_vocab(s->model);

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx   = (uint32_t) nCtx;
    cparams.n_batch  = 512;
    cparams.n_ubatch = 512;
    int n_decode = 4;
    int n_prefill = 6;
    char prop[PROP_VALUE_MAX] = {0};
    if (__system_property_get("debug.llama.nthreads", prop) > 0) {
        int v = atoi(prop);
        if (v >= 1 && v <= 16) { n_decode = v; n_prefill = v; }
    }
    cparams.n_threads       = n_decode;
    cparams.n_threads_batch = n_prefill;
    LOGI("n_threads=%d n_threads_batch=%d", n_decode, n_prefill);
    cparams.flash_attn_type = flashAttn ? LLAMA_FLASH_ATTN_TYPE_ENABLED
                                        : LLAMA_FLASH_ATTN_TYPE_AUTO;
    ggml_type kv_type = GGML_TYPE_Q8_0;
    if (__system_property_get("debug.llama.kvtype", prop) > 0 && strcmp(prop, "f16") == 0) {
        kv_type = GGML_TYPE_F16;
    }
    cparams.type_k = kv_type;
    cparams.type_v = kv_type;
    LOGI("kv cache type=%s", kv_type == GGML_TYPE_F16 ? "f16" : "q8_0");
    s->ctx = llama_init_from_model(s->model, cparams);
    if (!s->ctx) {
        LOGW("context init failed");
        return 0;
    }
    s->n_ctx = (int) nCtx;

    auto sparams = llama_sampler_chain_default_params();
    s->smpl = llama_sampler_chain_init(sparams);
    llama_sampler_chain_add(s->smpl,
        llama_sampler_init_penalties( 128,  1.1f,  0.0f,  0.0f));
    if (temp <= 0.0f) {
        llama_sampler_chain_add(s->smpl, llama_sampler_init_greedy());
    } else {
        if (topK > 0) llama_sampler_chain_add(s->smpl, llama_sampler_init_top_k((int) topK));
        llama_sampler_chain_add(s->smpl, llama_sampler_init_top_p(topP, 1));
        llama_sampler_chain_add(s->smpl, llama_sampler_init_temp(temp));
        llama_sampler_chain_add(s->smpl, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));
    }

    LOGI("model loaded on %s backend (n_ctx=%d, ngl=%d)", s->backend.c_str(), nCtx, (int) nGpuLayers);

    jlong handle = reinterpret_cast<jlong>(s.get());
    {
        std::lock_guard<std::mutex> lk(g_reg_mtx);
        g_sessions[handle] = s;
    }
    return handle;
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
Java_com_coding_assistant_ai_LlamaEngine_nativeCancel(JNIEnv*, jobject, jlong h) {
    auto s = acquire(h);
    if (s) s->cancel = true;
}

JNIEXPORT jint JNICALL
Java_com_coding_assistant_ai_LlamaEngine_nativeCountTokens(
        JNIEnv* env, jobject, jlong h, jstring jText) {
    auto s = acquire(h);
    if (!s || !s->vocab || !jText) return 0;
    const char* t = env->GetStringUTFChars(jText, nullptr);
    if (!t) return 0;
    const int len = (int) strlen(t);
    int n = -llama_tokenize(s->vocab, t, len, nullptr, 0, false, true);
    env->ReleaseStringUTFChars(jText, t);
    return n < 0 ? 0 : n;
}

JNIEXPORT jstring JNICALL
Java_com_coding_assistant_ai_LlamaEngine_nativeApplyChatTemplate(
        JNIEnv* env, jobject, jlong h, jobjectArray jRoles, jobjectArray jContents,
        jboolean addAssistant) {
    auto s = acquire(h);
    if (!s || !s->model) return env->NewStringUTF("");
    const char* tmpl = llama_model_chat_template(s->model, nullptr);
    if (!tmpl) return env->NewStringUTF("");

    const int n = env->GetArrayLength(jRoles);
    if (n != env->GetArrayLength(jContents)) return env->NewStringUTF("");

    std::vector<jstring> jr(n), jc(n);
    std::vector<const char*> cr(n), cc(n);
    std::vector<llama_chat_message> msgs(n);
    size_t total = 0;
    for (int i = 0; i < n; i++) {
        jr[i] = (jstring) env->GetObjectArrayElement(jRoles, i);
        jc[i] = (jstring) env->GetObjectArrayElement(jContents, i);
        cr[i] = env->GetStringUTFChars(jr[i], nullptr);
        cc[i] = env->GetStringUTFChars(jc[i], nullptr);
        msgs[i].role = cr[i];
        msgs[i].content = cc[i];
        total += strlen(cr[i]) + strlen(cc[i]);
    }

    std::vector<char> buf(total * 2 + 1024);
    int32_t written = llama_chat_apply_template(tmpl, msgs.data(), (size_t) n,
                                                (bool) addAssistant, buf.data(), (int32_t) buf.size());
    if (written > (int32_t) buf.size()) {
        buf.resize(written + 1);
        written = llama_chat_apply_template(tmpl, msgs.data(), (size_t) n,
                                            (bool) addAssistant, buf.data(), (int32_t) buf.size());
    }

    for (int i = 0; i < n; i++) {
        env->ReleaseStringUTFChars(jr[i], cr[i]);
        env->ReleaseStringUTFChars(jc[i], cc[i]);
        env->DeleteLocalRef(jr[i]);
        env->DeleteLocalRef(jc[i]);
    }

    if (written < 0) {
        LOGW("chat template not supported by llama.cpp renderer — using fallback format");
        return env->NewStringUTF("");
    }
    return env->NewStringUTF(std::string(buf.data(), written).c_str());
}

JNIEXPORT jstring JNICALL
Java_com_coding_assistant_ai_LlamaEngine_nativeGenerate(
        JNIEnv* env, jobject, jlong h, jstring jPrompt, jint maxTokens, jint nKeepHead, jobject cb) {
    auto sp = acquire(h);
    if (!sp || !sp->ctx) return env->NewStringUTF("");
    Session* s = sp.get();
    std::lock_guard<std::mutex> gen_lock(s->gen_mtx);
    s->cancel = false;

    const char* prompt = env->GetStringUTFChars(jPrompt, nullptr);
    std::string promptStr(prompt);
    env->ReleaseStringUTFChars(jPrompt, prompt);

    int n_prompt = -llama_tokenize(s->vocab, promptStr.c_str(), (int) promptStr.size(),
                                   nullptr, 0, true, true);
    std::vector<llama_token> tokens(n_prompt);
    if (llama_tokenize(s->vocab, promptStr.c_str(), (int) promptStr.size(),
                       tokens.data(), (int) tokens.size(), true, true) < 0) {
        return env->NewStringUTF("");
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

    llama_memory_t mem = llama_get_memory(s->ctx);
    int n_keep = 0;
    if (!s->cached_tokens.empty() && llama_memory_seq_pos_min(mem, 0) == 0) {
        const int lim = (int) std::min(s->cached_tokens.size(), tokens.size());
        while (n_keep < lim && s->cached_tokens[n_keep] == tokens[n_keep]) n_keep++;
        if (n_keep >= n_tok) n_keep = n_tok - 1;
        if (n_keep < 0) n_keep = 0;
    }

    if (n_keep == 0) {
        llama_memory_clear(mem, true);
        s->n_past = 0;
    } else {
        llama_memory_seq_rm(mem, 0, n_keep, -1);
        s->n_past = n_keep;
    }

    const int n_batch = 512;
    const int64_t t_start = ggml_time_us();
    for (int i = n_keep; i < n_tok && !s->cancel; i += n_batch) {
        int n = n_tok - i; if (n > n_batch) n = n_batch;
        llama_batch batch = llama_batch_get_one(tokens.data() + i, n);
        if (llama_decode(s->ctx, batch) != 0) {
            LOGW("prompt decode failed at %d/%d", i, n_tok);
            s->cached_tokens.clear();
            return env->NewStringUTF("");
        }
        s->n_past += n;
    }
    const int64_t t_prefill = ggml_time_us();
    const int n_prefilled = n_tok - n_keep;

    if (s->cancel) { s->cached_tokens.clear(); return env->NewStringUTF(""); }
    s->cached_tokens = tokens;

    int n_gen = 0;
    std::string out = sample_and_stream(env, s, (int) maxTokens, cb, &n_gen, &s->cached_tokens);
    const int64_t t_end = ggml_time_us();

    const double pp_tps = (t_prefill > t_start && n_prefilled > 0)
        ? n_prefilled * 1e6 / (t_prefill - t_start) : 0.0;
    const double tg_tps = (t_end > t_prefill && n_gen > 0) ? n_gen * 1e6 / (t_end - t_prefill) : 0.0;
    s->last_pp_tps = (float) pp_tps;
    s->last_tg_tps = (float) tg_tps;
    LOGI("perf[%s]: prefill %.1f t/s (%d/%d tok, %d cached%s), decode %.1f t/s (%d tok)",
         s->backend.c_str(), pp_tps, n_prefilled, n_tok, n_keep, trimmed ? ", TRIMMED" : "",
         tg_tps, n_gen);
    return env->NewStringUTF(out.c_str());
}

JNIEXPORT jboolean JNICALL
Java_com_coding_assistant_ai_LlamaEngine_nativeInitMtmd(
        JNIEnv* env, jobject, jlong h, jstring jMmproj, jboolean useGpu) {
    auto s = acquire(h);
    if (!s || !s->model) return JNI_FALSE;
    if (s->mctx) return JNI_TRUE;

    const char* mm = env->GetStringUTFChars(jMmproj, nullptr);
    auto p = mtmd_context_params_default();
    p.use_gpu         = (bool) useGpu;
    p.print_timings   = false;
    p.n_threads       = 6;
    p.media_marker    = mtmd_default_marker();
    p.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_AUTO;
    p.warmup          = false;
    s->mctx = mtmd_init_from_file(mm, s->model, p);
    env->ReleaseStringUTFChars(jMmproj, mm);

    if (!s->mctx) { LOGW("mtmd init failed"); return JNI_FALSE; }
    LOGI("mtmd ready (vision=%d, audio=%d)",
         (int) mtmd_support_vision(s->mctx), (int) mtmd_support_audio(s->mctx));
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_coding_assistant_ai_LlamaEngine_nativeMultimodalReady(JNIEnv*, jobject, jlong h) {
    auto s = acquire(h);
    return (s && s->mctx) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL
Java_com_coding_assistant_ai_LlamaEngine_nativeGenerateMultimodal(
        JNIEnv* env, jobject, jlong h, jstring jPrompt, jobjectArray jPaths,
        jint maxTokens, jobject cb, jobjectArray jErr) {
    auto setErr = [&](const char* msg) {
        if (jErr && env->GetArrayLength(jErr) > 0) {
            jstring js = env->NewStringUTF(msg);
            env->SetObjectArrayElement(jErr, 0, js);
            env->DeleteLocalRef(js);
        }
    };
    auto sp = acquire(h);
    if (!sp || !sp->ctx) { setErr("engine not initialized"); return env->NewStringUTF(""); }
    Session* s = sp.get();
    if (!s->mctx)      { setErr("multimodal projector not loaded"); return env->NewStringUTF(""); }
    std::lock_guard<std::mutex> gen_lock(s->gen_mtx);
    s->cancel = false;

    const char* prompt = env->GetStringUTFChars(jPrompt, nullptr);
    std::string promptStr(prompt);
    env->ReleaseStringUTFChars(jPrompt, prompt);

    std::vector<mtmd_bitmap*> owned;
    std::vector<const mtmd_bitmap*> bmps;
    const int nPaths = jPaths ? env->GetArrayLength(jPaths) : 0;
    int nFailed = 0;
    for (int i = 0; i < nPaths; i++) {
        jstring js = (jstring) env->GetObjectArrayElement(jPaths, i);
        const char* p = env->GetStringUTFChars(js, nullptr);
        auto w = mtmd_helper_bitmap_init_from_file(s->mctx, p, false);
        LOGI("load media #%d '%s' -> %s", i, p, w.bitmap ? "ok" : "FAIL");
        env->ReleaseStringUTFChars(js, p);
        env->DeleteLocalRef(js);
        if (w.bitmap) { owned.push_back(w.bitmap); bmps.push_back(w.bitmap); }
        else nFailed++;
    }
    if (nFailed > 0) {
        for (auto* b : owned) mtmd_bitmap_free(b);
        setErr("could not load the attached image/audio file (it may have been deleted)");
        return env->NewStringUTF("");
    }

    mtmd_input_text txt;
    txt.text          = promptStr.c_str();
    txt.add_special   = true;
    txt.parse_special = true;

    mtmd_input_chunks* chunks = mtmd_input_chunks_init();
    int32_t rc = mtmd_tokenize(s->mctx, chunks, &txt, bmps.data(), bmps.size());
    if (rc != 0) {
        LOGW("mtmd_tokenize failed rc=%d (bitmaps=%zu)", rc, bmps.size());
        mtmd_input_chunks_free(chunks);
        for (auto* b : owned) mtmd_bitmap_free(b);
        setErr("failed to encode the attached media for this model");
        return env->NewStringUTF("");
    }

    llama_memory_clear(llama_get_memory(s->ctx), true);
    s->n_past = 0;
    s->cached_tokens.clear();
    llama_pos new_n_past = 0;
    int32_t er = mtmd_helper_eval_chunks(s->mctx, s->ctx, chunks, 0, 0, 512, true, &new_n_past);
    s->n_past = (int) new_n_past;
    mtmd_input_chunks_free(chunks);
    for (auto* b : owned) mtmd_bitmap_free(b);
    if (er != 0) {
        LOGW("mtmd_helper_eval_chunks failed er=%d", er);
        setErr("failed to evaluate the attached media");
        return env->NewStringUTF("");
    }

    std::string out = sample_and_stream(env, s, (int) maxTokens, cb);
    LOGI("mm generate done: %d chars out (n_past=%d)", (int) out.size(), s->n_past);
    return env->NewStringUTF(out.c_str());
}

JNIEXPORT void JNICALL
Java_com_coding_assistant_ai_LlamaEngine_nativeFree(JNIEnv*, jobject, jlong h) {
    std::shared_ptr<Session> s;
    {
        std::lock_guard<std::mutex> lk(g_reg_mtx);
        auto it = g_sessions.find(h);
        if (it == g_sessions.end()) return;
        s = it->second;
        g_sessions.erase(it);
    }
    s->cancel = true;
    {
        std::lock_guard<std::mutex> gen_lock(s->gen_mtx);
    }
}
}
