#include <jni.h>

#include <string>

#include "media_engine.h"

namespace {
std::string text(JNIEnv* env, jobject array, jsize index) {
    const auto bytes = static_cast<jbyteArray>(env->GetObjectArrayElement(static_cast<jobjectArray>(array), index));
    const jsize size = env->GetArrayLength(bytes);
    std::string value(size, '\0');
    env->GetByteArrayRegion(bytes, 0, size, reinterpret_cast<jbyte*>(value.data()));
    env->DeleteLocalRef(bytes);
    return value;
}

jbyteArray bytes(JNIEnv* env, const void* data, size_t size) {
    const jbyteArray array = env->NewByteArray(static_cast<jsize>(size));
    if (array) env->SetByteArrayRegion(array, 0, static_cast<jsize>(size), static_cast<const jbyte*>(data));
    return array;
}

class Attached {
public:
    explicit Attached(JavaVM* vm) : vm_(vm) {
        if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) == JNI_EDETACHED) mine_ = vm->AttachCurrentThread(&env, nullptr) == JNI_OK;
    }
    ~Attached() {
        if (mine_) vm_->DetachCurrentThread();
    }
    JNIEnv* env = nullptr;

private:
    JavaVM* vm_;
    bool mine_ = false;
};
}

extern "C" JNIEXPORT jbyteArray JNICALL Java_com_coding_assistant_media_MediaEngine_nativeDevices(JNIEnv* env, jobject) {
    const std::string devices = media_devices();
    return bytes(env, devices.data(), devices.size());
}

extern "C" JNIEXPORT jbyteArray JNICALL Java_com_coding_assistant_media_MediaEngine_nativeGenerate(
    JNIEnv* env, jobject, jobjectArray keys, jobjectArray values, jobject sink) {
    MediaOptions options;
    for (jsize i = 0; i < env->GetArrayLength(keys); ++i) options[text(env, keys, i)] = text(env, values, i);

    JavaVM* vm = nullptr;
    env->GetJavaVM(&vm);
    const jobject target = env->NewGlobalRef(sink);
    const jclass type = env->GetObjectClass(sink);
    const jmethodID on_progress = env->GetMethodID(type, "onProgress", "(II)V");
    const jmethodID on_frame = env->GetMethodID(type, "onFrame", "(IIIII[B)V");
    const jmethodID on_sound = env->GetMethodID(type, "onSound", "(II[F)V");
    const jmethodID on_log = env->GetMethodID(type, "onLog", "([B)V");

    MediaEvents events;
    events.progress = [&](int step, int steps) {
        const Attached at(vm);
        at.env->CallVoidMethod(target, on_progress, step, steps);
        at.env->ExceptionClear();
    };
    events.frame = [&](int index, int count, int width, int height, int channels, const uint8_t* pixels) {
        const Attached at(vm);
        const jbyteArray data = bytes(at.env, pixels, static_cast<size_t>(width) * height * channels);
        if (data) at.env->CallVoidMethod(target, on_frame, index, count, width, height, channels, data);
        at.env->ExceptionClear();
        at.env->DeleteLocalRef(data);
    };
    events.sound = [&](int rate, int channels, const float* samples, size_t frames) {
        const Attached at(vm);
        const jsize size = static_cast<jsize>(frames * channels);
        const jfloatArray data = at.env->NewFloatArray(size);
        if (data) {
            at.env->SetFloatArrayRegion(data, 0, size, samples);
            at.env->CallVoidMethod(target, on_sound, rate, channels, data);
        }
        at.env->ExceptionClear();
        at.env->DeleteLocalRef(data);
    };
    events.log = [&](const std::string& line) {
        const Attached at(vm);
        const jbyteArray data = bytes(at.env, line.data(), line.size());
        if (data) at.env->CallVoidMethod(target, on_log, data);
        at.env->ExceptionClear();
        at.env->DeleteLocalRef(data);
    };

    const std::string problem = media_generate(options, events);
    env->DeleteGlobalRef(target);
    return bytes(env, problem.data(), problem.size());
}
