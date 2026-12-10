#include <jni.h>

#include "octet/engine.hpp"

#include <array>
#include <mutex>
#include <stdexcept>

namespace {

std::mutex engineMutex;
std::shared_ptr<octet::Engine> engine;

std::shared_ptr<octet::Engine> currentEngine() {
    std::lock_guard lock(engineMutex);
    if (!engine) throw std::runtime_error("Engine unavailable");
    return engine;
}

template <class Result, class Call>
Result invoke(JNIEnv* env, Result failure, Call call) noexcept {
    try {
        return call();
    } catch (...) {
        if (!env->ExceptionCheck()) {
            if (const auto type = env->FindClass("java/io/IOException")) {
                env->ThrowNew(type, "Native download engine unavailable");
                env->DeleteLocalRef(type);
            }
        }
        return failure;
    }
}

std::string utf8(JNIEnv* env, jbyteArray input) {
    if (!input) throw std::invalid_argument("Missing engine input");
    std::string result(env->GetArrayLength(input), '\0');
    env->GetByteArrayRegion(input, 0, static_cast<jsize>(result.size()),
                            reinterpret_cast<jbyte*>(result.data()));
    if (env->ExceptionCheck()) throw std::runtime_error("Cannot read engine input");
    return result;
}

jobjectArray encode(JNIEnv* env, const std::vector<octet::TaskSnapshot>& snapshots) {
    constexpr jsize fields = 9;
    if (snapshots.size() > static_cast<std::size_t>(INT32_MAX / fields)) {
        throw std::runtime_error("Too many transfer snapshots");
    }
    const auto type = env->FindClass("[B");
    if (!type) return nullptr;
    const auto result = env->NewObjectArray(static_cast<jsize>(snapshots.size()) * fields, type, nullptr);
    env->DeleteLocalRef(type);
    if (!result) return nullptr;
    jsize index = 0;
    for (const auto& task : snapshots) {
        const std::array<std::string, fields> values = {
            task.id, std::string(octet::stateName(task.state)), task.displayName,
            task.totalBytes ? std::to_string(*task.totalBytes) : "",
            std::to_string(task.downloadedBytes), std::to_string(task.downloadRate),
            std::to_string(static_cast<int>(task.error.code)), std::to_string(task.error.httpStatus),
            task.destination.string()
        };
        for (const auto& value : values) {
            const auto length = static_cast<jsize>(value.size());
            const auto bytes = env->NewByteArray(length);
            if (!bytes) return nullptr;
            env->SetByteArrayRegion(bytes, 0, length, reinterpret_cast<const jbyte*>(value.data()));
            if (!env->ExceptionCheck()) env->SetObjectArrayElement(result, index++, bytes);
            env->DeleteLocalRef(bytes);
            if (env->ExceptionCheck()) return nullptr;
        }
    }
    return result;
}

}

extern "C" JNIEXPORT jstring JNICALL
Java_com_caspianrz_octet_engine_NativeEngine_version(JNIEnv* env, jobject) {
    return env->NewStringUTF(octet::Engine::version().data());
}

extern "C" JNIEXPORT void JNICALL
Java_com_caspianrz_octet_engine_NativeEngine_initialize(
    JNIEnv* env, jobject, jbyteArray root, jbyteArray caDirectory) {
    invoke(env, false, [&] {
        std::lock_guard lock(engineMutex);
        if (!engine) engine = std::make_shared<octet::Engine>(
            octet::EngineConfig{utf8(env, root), utf8(env, caDirectory)});
        return true;
    });
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_caspianrz_octet_engine_NativeEngine_add(
    JNIEnv* env, jobject, jbyteArray id, jbyteArray url, jbyteArray name) {
    return invoke<jboolean>(env, JNI_FALSE, [&] {
        return currentEngine()->add({utf8(env, id), utf8(env, url), utf8(env, name), {}});
    });
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_caspianrz_octet_engine_NativeEngine_command(
    JNIEnv* env, jobject, jint action, jbyteArray encodedId, jboolean deleteFiles) {
    return invoke<jboolean>(env, JNI_FALSE, [&] {
        const auto instance = currentEngine();
        const auto id = utf8(env, encodedId);
        switch (action) {
            case 0: return instance->pause(id);
            case 1: return instance->resume(id);
            case 2: return instance->cancel(id);
            case 3: return instance->retry(id);
            case 4: return instance->remove(id, deleteFiles == JNI_TRUE);
            default: return false;
        }
    });
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_caspianrz_octet_engine_NativeEngine_transfers(JNIEnv* env, jobject, jboolean changedOnly) {
    return invoke<jobjectArray>(env, nullptr, [&] {
        const auto instance = currentEngine();
        return encode(env, changedOnly == JNI_TRUE ? instance->pollEvents() : instance->snapshot());
    });
}

extern "C" JNIEXPORT void JNICALL
Java_com_caspianrz_octet_engine_NativeEngine_shutdown(JNIEnv* env, jobject) {
    invoke(env, false, [&] {
        std::lock_guard lock(engineMutex);
        if (engine) engine->shutdown();
        engine.reset();
        return true;
    });
}
