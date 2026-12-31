#include <jni.h>
#include <string>
#include <vector>
#include <mutex>
#include <cstdint>
#include <cstring>

#include "tinyasr.h"

static tinyasr_models* g_models = nullptr;
static std::mutex g_mutex;

static jstring makeString(JNIEnv* env, const std::string& value) {
    return env->NewStringUTF(value.c_str());
}

static void throwError(JNIEnv* env, const char* message) {
    jclass cls = env->FindClass("java/lang/IllegalStateException");
    if (cls != nullptr) {
        env->ThrowNew(cls, message);
    }
}

// TinyASR returns JSON arrays. Merge their contents into one flat array.
static void drainResults(
    tinyasr_file* file,
    std::string& result,
    bool& first
) {
    const char* part;

    while ((part = tinyasr_file_next(file)) != nullptr) {
        const char* begin = std::strchr(part, '[');
        const char* end = std::strrchr(part, ']');

        if (begin == nullptr || end == nullptr || end <= begin) {
            continue;
        }

        std::string content(begin + 1, end);

        if (content.empty()) {
            continue;
        }

        if (!first) {
            result += ",";
        }

        result += content;
        first = false;
    }
}

extern "C"
JNIEXPORT jstring JNICALL
Java_com_clipforge_ai_NativeAsr_nativeLoad(
    JNIEnv* env,
    jobject,
    jstring asrPath,
    jstring vadPath
) {
    const char* asr = env->GetStringUTFChars(asrPath, nullptr);
    if (asr == nullptr) return nullptr;

    const char* vad = env->GetStringUTFChars(vadPath, nullptr);
    if (vad == nullptr) {
        env->ReleaseStringUTFChars(asrPath, asr);
        return nullptr;
    }

    char error[1024] = {0};

    std::lock_guard<std::mutex> lock(g_mutex);

    if (g_models != nullptr) {
        tinyasr_free(g_models);
        g_models = nullptr;
    }

    g_models = tinyasr_load_file(
        asr, vad, error, sizeof(error)
    );

    env->ReleaseStringUTFChars(asrPath, asr);
    env->ReleaseStringUTFChars(vadPath, vad);

    if (g_models == nullptr) {
        return makeString(
            env,
            error[0] ? error : "TinyASR model loading failed"
        );
    }

    return makeString(env, "OK");
}

extern "C"
JNIEXPORT jlong JNICALL
Java_com_clipforge_ai_NativeAsr_nativeCreateSession(
    JNIEnv* env,
    jobject,
    jstring language
) {
    const char* lang = env->GetStringUTFChars(language, nullptr);
    if (lang == nullptr) return 0;

    std::lock_guard<std::mutex> lock(g_mutex);

    if (g_models == nullptr) {
        env->ReleaseStringUTFChars(language, lang);
        throwError(env, "TinyASR models are not loaded");
        return 0;
    }

    char error[1024] = {0};

    tinyasr_file* file = tinyasr_file_new(
        g_models, lang, 0, error, sizeof(error)
    );

    env->ReleaseStringUTFChars(language, lang);

    if (file == nullptr) {
        throwError(
            env,
            error[0] ? error : "Could not create recognition session"
        );
        return 0;
    }

    return static_cast<jlong>(
        reinterpret_cast<intptr_t>(file)
    );
}

extern "C"
JNIEXPORT jstring JNICALL
Java_com_clipforge_ai_NativeAsr_nativePush(
    JNIEnv* env,
    jobject,
    jlong handle,
    jfloatArray audio
) {
    std::lock_guard<std::mutex> lock(g_mutex);

    auto* file = reinterpret_cast<tinyasr_file*>(
        static_cast<intptr_t>(handle)
    );

    if (file == nullptr) {
        throwError(env, "Invalid recognition session");
        return nullptr;
    }

    if (audio == nullptr) {
        throwError(env, "Audio buffer is null");
        return nullptr;
    }

    jsize length = env->GetArrayLength(audio);

    if (length == 0) {
        return makeString(env, "[]");
    }

    std::vector<jfloat> buffer(static_cast<size_t>(length));

    env->GetFloatArrayRegion(
        audio, 0, length, buffer.data()
    );

    if (env->ExceptionCheck()) {
        return nullptr;
    }

    tinyasr_file_push(
        file,
        buffer.data(),
        static_cast<size_t>(length)
    );

    std::string result = "[";
    bool first = true;

    drainResults(file, result, first);

    result += "]";
    return makeString(env, result);
}

extern "C"
JNIEXPORT jstring JNICALL
Java_com_clipforge_ai_NativeAsr_nativeFinishSession(
    JNIEnv* env,
    jobject,
    jlong handle
) {
    std::lock_guard<std::mutex> lock(g_mutex);

    auto* file = reinterpret_cast<tinyasr_file*>(
        static_cast<intptr_t>(handle)
    );

    if (file == nullptr) {
        throwError(env, "Invalid recognition session");
        return nullptr;
    }

    tinyasr_file_finish(file);

    std::string result = "[";
    bool first = true;

    drainResults(file, result, first);

    result += "]";

    tinyasr_file_free(file);

    return makeString(env, result);
}

extern "C"
JNIEXPORT void JNICALL
Java_com_clipforge_ai_NativeAsr_nativeDestroySession(
    JNIEnv*,
    jobject,
    jlong handle
) {
    std::lock_guard<std::mutex> lock(g_mutex);

    auto* file = reinterpret_cast<tinyasr_file*>(
        static_cast<intptr_t>(handle)
    );

    if (file != nullptr) {
        tinyasr_file_free(file);
    }
}

extern "C"
JNIEXPORT void JNICALL
Java_com_clipforge_ai_NativeAsr_nativeClose(
    JNIEnv*,
    jobject
) {
    std::lock_guard<std::mutex> lock(g_mutex);

    if (g_models != nullptr) {
        tinyasr_free(g_models);
        g_models = nullptr;
    }
}
