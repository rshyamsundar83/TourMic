#include <jni.h>
#include <stdint.h>
#include "rnnoise.h"

/* RNNoise (BSD licence, Xiph.Org / Mozilla): AI noise suppression for 48 kHz mono, 480-sample frames. */

JNIEXPORT jlong JNICALL Java_com_tripmic_app_RnNoise_nativeCreate(JNIEnv *env, jobject thiz) {
    return (jlong)(intptr_t) rnnoise_create(NULL);
}

JNIEXPORT void JNICALL Java_com_tripmic_app_RnNoise_nativeDestroy(JNIEnv *env, jobject thiz, jlong h) {
    if (h) rnnoise_destroy((DenoiseState *)(intptr_t) h);
}

/* in/out: 480 floats in 16-bit sample scale. Returns speech probability 0..1. */
JNIEXPORT jfloat JNICALL Java_com_tripmic_app_RnNoise_nativeProcess(JNIEnv *env, jobject thiz, jlong h, jfloatArray in, jfloatArray out) {
    jfloat *pi = (*env)->GetFloatArrayElements(env, in, NULL);
    jfloat *po = (*env)->GetFloatArrayElements(env, out, NULL);
    float v = rnnoise_process_frame((DenoiseState *)(intptr_t) h, po, pi);
    (*env)->ReleaseFloatArrayElements(env, in, pi, JNI_ABORT);
    (*env)->ReleaseFloatArrayElements(env, out, po, 0);
    return v;
}
