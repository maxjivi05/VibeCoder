#pragma once
#include <jni.h>
#include <string>
#include <atomic>
#include <memory>

// LiteRT-LM Engine Header
#include "litert/llm/engine.h"

class NPUEngine {
public:
    NPUEngine(JNIEnv* env, const std::string& model_path, jobject streamer_obj);
    ~NPUEngine();

    bool initialize();
    void generate(const std::string& prompt);
    void requestCancel();

private:
    void tuneWALTGovernor(bool high_performance);

    std::string model_path_;
    std::atomic<bool> cancel_requested_{false};

    // JNI Components for Streaming
    JavaVM* jvm_ = nullptr;
    jobject streamer_obj_ = nullptr;
    jmethodID on_token_method_id_ = nullptr;

    // LiteRT-LM Core
    std::unique_ptr<litert::llm::Engine> litert_engine_;
};
