#include <jni.h>

extern "C" {

JNIEXPORT jint JNICALL
Java_dev_kugou_kugouhook_seamless_SeamlessNativeBridge_nativeInstallHook(JNIEnv*, jclass) {
    return -100; // Unsupported ABI (32-bit)
}

JNIEXPORT jint JNICALL
Java_dev_kugou_kugouhook_seamless_SeamlessNativeBridge_nativeUninstallHook(JNIEnv*, jclass) {
    return 0;
}

JNIEXPORT void JNICALL
Java_dev_kugou_kugouhook_seamless_SeamlessNativeBridge_nativeSetPassthrough(JNIEnv*, jclass) {}

JNIEXPORT jboolean JNICALL
Java_dev_kugou_kugouhook_seamless_SeamlessNativeBridge_nativeStartRecording(JNIEnv*, jclass, jstring) {
    return JNI_FALSE;
}

JNIEXPORT jlongArray JNICALL
Java_dev_kugou_kugouhook_seamless_SeamlessNativeBridge_nativeStopRecording(JNIEnv* env, jclass) {
    jlong arr[5] = {0, 44100, 0, 0, 4};
    jlongArray out = env->NewLongArray(5);
    if (out) env->SetLongArrayRegion(out, 0, 5, arr);
    return out;
}

JNIEXPORT void JNICALL
Java_dev_kugou_kugouhook_seamless_SeamlessNativeBridge_nativeSetMaxLoopWraps(JNIEnv*, jclass, jint) {}

JNIEXPORT void JNICALL
Java_dev_kugou_kugouhook_seamless_SeamlessNativeBridge_nativeRearmKeepingRing(JNIEnv*, jclass) {}

JNIEXPORT void JNICALL
Java_dev_kugou_kugouhook_seamless_SeamlessNativeBridge_nativeArmCapture(
    JNIEnv*, jclass, jlong, jlong, jlong, jint
) {}

JNIEXPORT jboolean JNICALL
Java_dev_kugou_kugouhook_seamless_SeamlessNativeBridge_nativeLoadRingFromFile(
    JNIEnv*, jclass, jstring, jlong, jlong, jlong, jlong, jint, jint, jboolean
) {
    return JNI_FALSE;
}

JNIEXPORT jlong JNICALL
Java_dev_kugou_kugouhook_seamless_SeamlessNativeBridge_nativeGetLoopDisplayPosMs(JNIEnv*, jclass) {
    return -1;
}

JNIEXPORT jlongArray JNICALL
Java_dev_kugou_kugouhook_seamless_SeamlessNativeBridge_nativeGetStats(JNIEnv* env, jclass) {
    jlong arr[12] = {0};
    jlongArray out = env->NewLongArray(12);
    if (out) env->SetLongArrayRegion(out, 0, 12, arr);
    return out;
}

JNIEXPORT jstring JNICALL
Java_dev_kugou_kugouhook_seamless_SeamlessNativeBridge_nativeAnalyzeFile(
    JNIEnv* env, jclass, jstring, jstring, jint, jint, jint
) {
    return env->NewStringUTF("{\"error\":\"32-bit ABI unsupported\"}");
}

} // extern "C"
