#include <jni.h>

#include "octet/engine.hpp"

extern "C" JNIEXPORT jstring JNICALL
Java_com_caspianrz_octet_engine_NativeEngine_version(JNIEnv* env, jobject) {
    const octet::Engine engine;
    const auto version = engine.version();
    // The engine version is a null-terminated ASCII build string.
    return env->NewStringUTF(version.data());
}
