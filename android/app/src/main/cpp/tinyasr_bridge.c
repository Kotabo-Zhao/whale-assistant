#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include "tinyasr.h"

typedef struct {
    tinyasr_models *model;
    tinyasr_session *session;
} WhaleAsr;

static WhaleAsr *from_handle(jlong handle) {
    return (WhaleAsr *)(intptr_t)handle;
}

static jbyteArray bytes(JNIEnv *env, const char *text) {
    if (!text) return NULL;
    size_t n = strlen(text);
    if (n > INT32_MAX) return NULL;
    jbyteArray result = (*env)->NewByteArray(env, (jsize)n);
    if (result) (*env)->SetByteArrayRegion(env, result, 0, (jsize)n, (const jbyte *)text);
    return result;
}

JNIEXPORT jlong JNICALL
Java_io_deepseekharness_mobile_companion_TinyAsrNative_nativeOpen(
    JNIEnv *env, jobject self, jstring model, jstring vad) {
    (void)self;
    if (!model || !vad) return 0;
    const char *m = (*env)->GetStringUTFChars(env, model, NULL);
    if (!m) return 0;
    const char *v = (*env)->GetStringUTFChars(env, vad, NULL);
    if (!v) { (*env)->ReleaseStringUTFChars(env, model, m); return 0; }
    char error[512] = {0};
    WhaleAsr *asr = calloc(1, sizeof(*asr));
    if (asr) asr->model = tinyasr_load_file(m, v, error, sizeof(error));
    (*env)->ReleaseStringUTFChars(env, model, m);
    (*env)->ReleaseStringUTFChars(env, vad, v);
    if (asr && asr->model) {
        tinyasr_set_threads(asr->model, 2);
        asr->session = tinyasr_session_new(asr->model, "zh-Hans", NULL, 4, 0, error, sizeof(error));
        if (asr->session) return (jlong)(intptr_t)asr;
        tinyasr_free(asr->model);
    }
    free(asr);
    return 0;
}

JNIEXPORT jbyteArray JNICALL
Java_io_deepseekharness_mobile_companion_TinyAsrNative_nativePush(
    JNIEnv *env, jobject self, jlong handle, jshortArray pcm, jint n) {
    (void)self;
    WhaleAsr *asr = from_handle(handle);
    if (!asr || !pcm || n <= 0 || n > 16000 || n > (*env)->GetArrayLength(env, pcm)) return NULL;
    jshort samples[16000];
    float input[16000];
    (*env)->GetShortArrayRegion(env, pcm, 0, n, samples);
    if ((*env)->ExceptionCheck(env)) return NULL;
    for (jint i = 0; i < n; ++i) input[i] = (float)samples[i] / 32768.0f;
    return bytes(env, tinyasr_session_push(asr->session, input, (size_t)n));
}

JNIEXPORT jbyteArray JNICALL
Java_io_deepseekharness_mobile_companion_TinyAsrNative_nativeFinish(
    JNIEnv *env, jobject self, jlong handle) {
    (void)self;
    WhaleAsr *asr = from_handle(handle);
    return asr ? bytes(env, tinyasr_session_finish(asr->session)) : NULL;
}

JNIEXPORT void JNICALL
Java_io_deepseekharness_mobile_companion_TinyAsrNative_nativeClose(
    JNIEnv *env, jobject self, jlong handle) {
    (void)env; (void)self;
    WhaleAsr *asr = from_handle(handle);
    if (!asr) return;
    tinyasr_session_free(asr->session);
    tinyasr_free(asr->model);
    free(asr);
}
