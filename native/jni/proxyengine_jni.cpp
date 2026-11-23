#include <jni.h>

struct EngineHandle {
    JavaVM* vm;
    jobject callback;
};

extern "C"
JNIEXPORT jlong JNICALL
Java_com_example_proxyclient_engine_NativeProxyEngine_nativeCreate(
        JNIEnv* env,
        jobject /* thiz */,
        jobject callback) {
    auto* handle = new EngineHandle();
    env->GetJavaVM(&handle->vm);
    handle->callback = env->NewGlobalRef(callback);
    return reinterpret_cast<jlong>(handle);
}

extern "C"
JNIEXPORT jint JNICALL
Java_com_example_proxyclient_engine_NativeProxyEngine_nativeStart(
        JNIEnv* /* env */,
        jobject /* thiz */,
        jlong handlePtr,
        jint /* tunFd */,
        jstring /* configJson */) {
    if (handlePtr == 0) {
        return -1;
    }
    // The Android app layer is implemented, but the vendored/patch-carrying native
    // engine still needs to be built into this JNI bridge.
    return -2;
}

extern "C"
JNIEXPORT void JNICALL
Java_com_example_proxyclient_engine_NativeProxyEngine_nativeStop(
        JNIEnv* /* env */,
        jobject /* thiz */,
        jlong /* handlePtr */) {
}

extern "C"
JNIEXPORT jstring JNICALL
Java_com_example_proxyclient_engine_NativeProxyEngine_nativeGetVersion(
        JNIEnv* env,
        jobject /* thiz */,
        jlong /* handlePtr */) {
    return env->NewStringUTF("adapter-placeholder");
}

extern "C"
JNIEXPORT void JNICALL
Java_com_example_proxyclient_engine_NativeProxyEngine_nativeDestroy(
        JNIEnv* env,
        jobject /* thiz */,
        jlong handlePtr) {
    if (handlePtr == 0) {
        return;
    }
    auto* handle = reinterpret_cast<EngineHandle*>(handlePtr);
    if (handle->callback != nullptr) {
        env->DeleteGlobalRef(handle->callback);
    }
    delete handle;
}
