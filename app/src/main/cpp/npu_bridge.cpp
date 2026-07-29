#include "npu_bridge.h"
#include <android/log.h>
#include <cstdlib>
#include <thread>

#define LOG_TAG "NPUEngine_JNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

JavaVM* g_jvm = nullptr;

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* reserved) {
    g_jvm = vm;
    return JNI_VERSION_1_6;
}

NPUEngine::NPUEngine(JNIEnv* env, const std::string& model_path, jobject streamer_obj)
    : model_path_(model_path), cancel_requested_(false) {
    env->GetJavaVM(&jvm_);
    streamer_obj_ = env->NewGlobalRef(streamer_obj);
    jclass streamer_class = env->GetObjectClass(streamer_obj_);

    on_token_method_id_ = env->GetMethodID(streamer_class, "onToken", "(I)V");
    env->DeleteLocalRef(streamer_class);
}

NPUEngine::~NPUEngine() {
    if (streamer_obj_ && jvm_) {
        JNIEnv* env = nullptr;
        bool attached = false;
        if (jvm_->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) {
            jvm_->AttachCurrentThread(&env, nullptr);
            attached = true;
        }
        env->DeleteGlobalRef(streamer_obj_);
        if (attached) jvm_->DetachCurrentThread();
    }
}

void NPUEngine::tuneWALTGovernor(bool high_performance) {
    const char* governor = high_performance ? "performance" : "walt";

    std::string cmd = std::string("su -c 'echo ") + governor + " > /sys/devices/system/cpu/cpufreq/policy0/scaling_governor'";
    system(cmd.c_str());

    if (high_performance) {
        LOGI("WALT governor spiked for prompt ingestion.");
    } else {
        LOGI("WALT governor restored to baseline for token decoding.");
    }
}

bool NPUEngine::initialize() {
    LOGI("Initializing LiteRT-LM Engine with QNN Delegate for %s", model_path_.c_str());

    litert::llm::EngineConfig config;
    config.model_path = model_path_;
    config.backend = litert::llm::Backend::NPU;

    litert::llm::QnnDelegateOptions qnn_options;
    qnn_options.backend_type = litert::llm::QnnBackendType::HTP;
    qnn_options.precision = litert::llm::QnnPrecision::FP8_INT2;
    config.qnn_options = qnn_options;

    litert_engine_ = std::make_unique<litert::llm::Engine>(config);
    if (!litert_engine_->Initialize()) {
        LOGE("Failed to initialize LiteRT-LM QNN engine.");
        return false;
    }
    return true;
}

void NPUEngine::generate(const std::string& prompt) {
    cancel_requested_ = false;

    tuneWALTGovernor(true);

    auto conversation = litert_engine_->CreateConversation();
    auto response_stream = conversation->SendMessageStream(prompt);

    tuneWALTGovernor(false);

    JNIEnv* env = nullptr;
    bool attached = false;
    if (jvm_->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) {
        jvm_->AttachCurrentThread(&env, nullptr);
        attached = true;
    }

    for (const auto& chunk : *response_stream) {
        if (cancel_requested_.load()) {
            LOGI("Inference generation cancelled via UI layer.");
            break;
        }

        env->CallVoidMethod(streamer_obj_, on_token_method_id_, chunk.token_id);
    }

    if (attached) {
        jvm_->DetachCurrentThread();
    }
}

void NPUEngine::requestCancel() {
    cancel_requested_ = true;
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_coding_assistant_ai_NpuBridge_nativeInit(JNIEnv* env, jobject thiz, jstring model_path, jobject streamer) {
    const char* path = env->GetStringUTFChars(model_path, nullptr);
    auto* engine = new NPUEngine(env, path, streamer);
    env->ReleaseStringUTFChars(model_path, path);

    if (!engine->initialize()) {
        delete engine;
        return 0;
    }
    return reinterpret_cast<jlong>(engine);
}

extern "C" JNIEXPORT void JNICALL
Java_com_coding_assistant_ai_NpuBridge_nativeGenerate(JNIEnv* env, jobject thiz, jlong ptr, jstring prompt) {
    auto* engine = reinterpret_cast<NPUEngine*>(ptr);
    if (engine) {
        const char* p = env->GetStringUTFChars(prompt, nullptr);
        engine->generate(p);
        env->ReleaseStringUTFChars(prompt, p);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_coding_assistant_ai_NpuBridge_nativeRequestCancel(JNIEnv* env, jobject thiz, jlong ptr) {
    auto* engine = reinterpret_cast<NPUEngine*>(ptr);
    if (engine) {
        engine->requestCancel();
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_coding_assistant_ai_NpuBridge_nativeDestroy(JNIEnv* env, jobject thiz, jlong ptr) {
    auto* engine = reinterpret_cast<NPUEngine*>(ptr);
    delete engine;
}
