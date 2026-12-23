#include <jni.h>

#include <atomic>
#include <mutex>
#include <string>
#include <vector>

#include "whisper.h"

namespace {
struct Speech {
    whisper_context * ctx = nullptr;
    std::atomic<int> progress{0};
    std::atomic<bool> stop{false};
    std::mutex running;
};

Speech * from(jlong handle) { return reinterpret_cast<Speech *>(handle); }
}

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_coding_assistant_voice_SpeechEngine_nativeOpen(JNIEnv * env, jobject, jstring path) {
    whisper_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
    auto params = whisper_context_default_params();
    params.use_gpu = false;
    const char * file = env->GetStringUTFChars(path, nullptr);
    whisper_context * ctx = whisper_init_from_file_with_params(file, params);
    env->ReleaseStringUTFChars(path, file);
    if (!ctx) return 0;
    auto * speech = new Speech();
    speech->ctx = ctx;
    return reinterpret_cast<jlong>(speech);
}

JNIEXPORT jbyteArray JNICALL
Java_com_coding_assistant_voice_SpeechEngine_nativeTranscribe(
        JNIEnv * env, jobject, jlong handle, jfloatArray samples, jint count, jint threads) {
    auto * speech = from(handle);
    std::lock_guard<std::mutex> lock(speech->running);
    std::vector<float> pcm(count);
    env->GetFloatArrayRegion(samples, 0, count, pcm.data());
    if (env->ExceptionCheck()) return nullptr;

    speech->progress = 0;
    auto params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    params.n_threads = threads;
    params.language = "auto";
    params.no_context = true;
    params.suppress_nst = true;
    params.print_progress = false;
    params.print_realtime = false;
    params.print_special = false;
    params.print_timestamps = false;
    params.progress_callback = [](whisper_context *, whisper_state *, int percent, void * data) {
        static_cast<Speech *>(data)->progress = percent;
    };
    params.progress_callback_user_data = speech;
    params.abort_callback = [](void * data) { return static_cast<Speech *>(data)->stop.load(); };
    params.abort_callback_user_data = speech;

    if (speech->stop || whisper_full(speech->ctx, params, pcm.data(), count) != 0) return nullptr;

    std::string out;
    const int segments = whisper_full_n_segments(speech->ctx);
    for (int i = 0; i < segments; i++) {
        if (whisper_full_get_segment_no_speech_prob(speech->ctx, i) > params.no_speech_thold) continue;
        out += std::to_string(whisper_full_get_segment_t0(speech->ctx, i) * 10);
        out += '\t';
        out += whisper_full_get_segment_text(speech->ctx, i);
        out += '\n';
    }
    jbyteArray bytes = env->NewByteArray((jsize) out.size());
    if (bytes) env->SetByteArrayRegion(bytes, 0, (jsize) out.size(), reinterpret_cast<const jbyte *>(out.data()));
    return bytes;
}

JNIEXPORT jint JNICALL
Java_com_coding_assistant_voice_SpeechEngine_nativeProgress(JNIEnv *, jobject, jlong handle) {
    return from(handle)->progress;
}

JNIEXPORT void JNICALL
Java_com_coding_assistant_voice_SpeechEngine_nativeStop(JNIEnv *, jobject, jlong handle) {
    from(handle)->stop = true;
}

JNIEXPORT void JNICALL
Java_com_coding_assistant_voice_SpeechEngine_nativeClose(JNIEnv *, jobject, jlong handle) {
    auto * speech = from(handle);
    whisper_free(speech->ctx);
    delete speech;
}

}
