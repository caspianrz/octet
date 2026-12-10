#include <jni.h>

#include "octet/engine.hpp"

#include <array>
#include <cmath>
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

jobjectArray encode(JNIEnv* env, const std::vector<std::string>& values) {
    if (values.size() > static_cast<std::size_t>(INT32_MAX)) {
        throw std::runtime_error("Too many transfer fields");
    }
    const auto type = env->FindClass("[B");
    if (!type) return nullptr;
    const auto result = env->NewObjectArray(static_cast<jsize>(values.size()), type, nullptr);
    env->DeleteLocalRef(type);
    if (!result) return nullptr;
    jsize index = 0;
    for (const auto& value : values) {
        const auto length = static_cast<jsize>(value.size());
        const auto bytes = env->NewByteArray(length);
        if (!bytes) return nullptr;
        env->SetByteArrayRegion(bytes, 0, length, reinterpret_cast<const jbyte*>(value.data()));
        if (!env->ExceptionCheck()) env->SetObjectArrayElement(result, index++, bytes);
        env->DeleteLocalRef(bytes);
        if (env->ExceptionCheck()) return nullptr;
    }
    return result;
}

jobjectArray encode(JNIEnv* env, const std::vector<octet::TaskSnapshot>& snapshots) {
    std::vector<std::string> values;
    for (const auto& task : snapshots) {
        values.insert(values.end(), {
            task.id, std::string(octet::stateName(task.state)), task.displayName,
            task.totalBytes ? std::to_string(*task.totalBytes) : "",
            std::to_string(task.downloadedBytes), std::to_string(task.downloadRate),
            std::to_string(static_cast<int>(task.error.code)), std::to_string(task.error.httpStatus),
            task.destination.string(), std::to_string(task.uploadedBytes), std::to_string(task.uploadRate),
            std::to_string(task.connectedPeers), std::to_string(task.connectedSeeds),
            task.shareRatio ? std::to_string(*task.shareRatio) : ""
        });
    }
    return encode(env, values);
}

octet::TorrentOptions options(jboolean select, jboolean sequential, jboolean seed, jdouble ratio, jlong seconds) {
    octet::TorrentOptions result;
    result.selectFiles = select == JNI_TRUE;
    result.sequential = sequential == JNI_TRUE;
    result.seed = seed == JNI_TRUE;
    if (ratio > 0 && std::isfinite(ratio)) result.ratioLimit = ratio;
    if (seconds > 0) result.seedSeconds = seconds;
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
            case 5: return instance->recheck(id);
            case 6: return instance->reannounce(id);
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

extern "C" JNIEXPORT jboolean JNICALL
Java_com_caspianrz_octet_engine_NativeEngine_addTorrent(
    JNIEnv* env, jobject, jbyteArray id, jbyteArray source, jbyteArray name,
    jbyteArray metadata, jboolean select, jboolean seed, jdouble ratio, jlong seconds) {
    return invoke<jboolean>(env, JNI_FALSE, [&] {
        std::vector<char> bytes;
        if (metadata) {
            const auto size = env->GetArrayLength(metadata);
            if (size == 0 || size > 8 * 1024 * 1024) return false;
            bytes.resize(size);
            env->GetByteArrayRegion(metadata, 0, size, reinterpret_cast<jbyte*>(bytes.data()));
            if (env->ExceptionCheck()) return false;
        }
        return currentEngine()->addTorrent({utf8(env, id), utf8(env, source), utf8(env, name),
            std::move(bytes), options(select, false, seed, ratio, seconds)});
    });
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_caspianrz_octet_engine_NativeEngine_configureTorrents(
    JNIEnv* env, jobject, jboolean dht, jboolean pex, jboolean lsd, jint peers, jint active,
    jint down, jint up) {
    return invoke<jboolean>(env, JNI_FALSE, [&] {
        if (peers <= 0 || active <= 0 || down < 0 || up < 0) return false;
        octet::TorrentSessionOptions result;
        result.dht = dht == JNI_TRUE;
        result.pex = pex == JNI_TRUE;
        result.lsd = lsd == JNI_TRUE;
        result.connections = peers;
        result.activeDownloads = active;
        result.downloadLimit = down;
        result.uploadLimit = up;
        return currentEngine()->configureTorrents(result);
    });
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_caspianrz_octet_engine_NativeEngine_torrentOptions(
    JNIEnv* env, jobject, jbyteArray id, jboolean sequential, jboolean seed, jdouble ratio, jlong seconds) {
    return invoke<jboolean>(env, JNI_FALSE, [&] {
        return currentEngine()->torrentOptions(utf8(env, id), options(false, sequential, seed, ratio, seconds));
    });
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_caspianrz_octet_engine_NativeEngine_priorities(
    JNIEnv* env, jobject, jbyteArray id, jintArray input) {
    return invoke<jboolean>(env, JNI_FALSE, [&] {
        if (!input) return false;
        const auto size = env->GetArrayLength(input);
        if (size % 2 || size > 20000) return false;
        std::vector<jint> encoded(size);
        env->GetIntArrayRegion(input, 0, size, encoded.data());
        if (env->ExceptionCheck()) return false;
        std::vector<std::pair<int, octet::FilePriority>> values;
        for (jsize i = 0; i < size; i += 2) {
            if (encoded[i] < 0 || encoded[i + 1] < 0 || encoded[i + 1] > 3) return false;
            values.emplace_back(encoded[i], static_cast<octet::FilePriority>(encoded[i + 1]));
        }
        return currentEngine()->setFilePriorities(utf8(env, id), std::move(values));
    });
}

extern "C" JNIEXPORT jobjectArray JNICALL
Java_com_caspianrz_octet_engine_NativeEngine_torrentDetails(
    JNIEnv* env, jobject, jbyteArray encodedId, jboolean advanced) {
    return invoke<jobjectArray>(env, nullptr, [&] {
        const auto instance = currentEngine();
        const auto id = utf8(env, encodedId);
        auto detail = instance->torrentDetails(id);
        instance->requestTorrentDetails(id, advanced == JNI_TRUE);
        std::vector<std::string> values;
        if (!detail) return encode(env, values);
        values = {detail->v1, detail->v2, std::to_string(detail->size), std::to_string(detail->pieceSize),
            std::to_string(detail->pieces), detail->privateTorrent ? "1" : "0", detail->sequential ? "1" : "0",
            std::to_string(detail->files.size())};
        for (const auto& file : detail->files) {
            values.insert(values.end(), {std::to_string(file.index), file.path, std::to_string(file.size),
                std::to_string(file.downloaded), std::to_string(static_cast<int>(file.priority))});
        }
        values.push_back(std::to_string(detail->trackers.size()));
        for (const auto& tracker : detail->trackers) values.push_back(tracker);
        values.push_back(std::to_string(detail->peers.size()));
        for (const auto& peer : detail->peers) {
            values.insert(values.end(), {peer.endpoint, peer.client, std::to_string(peer.downloadRate),
                std::to_string(peer.uploadRate), std::to_string(peer.progress), peer.encrypted ? "1" : "0"});
        }
        return encode(env, values);
    });
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_caspianrz_octet_engine_NativeEngine_setNetworkAllowed(JNIEnv* env, jobject, jboolean allowed) {
    return invoke<jboolean>(env, JNI_FALSE, [&] {
        return currentEngine()->setNetworkAllowed(allowed == JNI_TRUE);
    });
}
