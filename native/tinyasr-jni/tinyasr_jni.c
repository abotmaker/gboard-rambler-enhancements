#define _GNU_SOURCE
#include <jni.h>
#include <malloc.h>
#include <sched.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "tinyasr.h"

static void write_err_out(JNIEnv *env, jobjectArray err_out, const char *msg) {
    if (err_out == NULL || msg == NULL) {
        return;
    }
    if ((*env)->GetArrayLength(env, err_out) > 0) {
        jstring s = (*env)->NewStringUTF(env, msg);
        if (s != NULL) {
            (*env)->SetObjectArrayElement(env, err_out, 0, s);
            (*env)->DeleteLocalRef(env, s);
        }
    }
}

/* Official big-core pinning helper from tinyasr.h. */
static int pin_to_big_cores(void) {
    int cap[CPU_SETSIZE];
    int n = 0;
    int max_cap = 0;
    int big = 0;
    for (; n < CPU_SETSIZE; n++) {
        char path[64];
        snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpu_capacity", n);
        FILE *f = fopen(path, "r");
        if (f == NULL) {
            break;
        }
        if (fscanf(f, "%d", &cap[n]) != 1) {
            cap[n] = 0;
        }
        fclose(f);
        if (cap[n] > max_cap) {
            max_cap = cap[n];
        }
    }
    cpu_set_t set;
    CPU_ZERO(&set);
    for (int i = 0; i < n; i++) {
        if (max_cap > 0 && cap[i] * 10 >= max_cap * 9) {
            CPU_SET(i, &set);
            big++;
        }
    }
    if (big > 0) {
        sched_setaffinity(0, sizeof(set), &set);
    }
    return big;
}

JNIEXPORT jint JNICALL
Java_dev_abotmaker_ramblerenhancements_RamblerTinyAsrNative_nativeVersion(
    JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    return (jint)tinyasr_version();
}

JNIEXPORT jint JNICALL
Java_dev_abotmaker_ramblerenhancements_RamblerTinyAsrNative_nativePinToBigCores(
    JNIEnv *env, jclass clazz) {
    (void)env;
    (void)clazz;
    return (jint)pin_to_big_cores();
}

JNIEXPORT jlong JNICALL
Java_dev_abotmaker_ramblerenhancements_RamblerTinyAsrNative_nativeLoadModels(
    JNIEnv *env, jclass clazz, jstring j_asr_path, jstring j_vad_path, jobjectArray err_out) {
    (void)clazz;
    if (j_asr_path == NULL || j_vad_path == NULL) {
        write_err_out(env, err_out, "asrPath and vadPath must not be null");
        return 0;
    }
    const char *asr_path = (*env)->GetStringUTFChars(env, j_asr_path, NULL);
    const char *vad_path = (*env)->GetStringUTFChars(env, j_vad_path, NULL);
    if (asr_path == NULL || vad_path == NULL) {
        if (asr_path != NULL) (*env)->ReleaseStringUTFChars(env, j_asr_path, asr_path);
        if (vad_path != NULL) (*env)->ReleaseStringUTFChars(env, j_vad_path, vad_path);
        write_err_out(env, err_out, "failed to read UTF path strings");
        return 0;
    }

    char err[512];
    err[0] = '\0';
    tinyasr_models *models = tinyasr_load_file(asr_path, vad_path, err, sizeof(err));

    (*env)->ReleaseStringUTFChars(env, j_asr_path, asr_path);
    (*env)->ReleaseStringUTFChars(env, j_vad_path, vad_path);

    if (models == NULL) {
        write_err_out(env, err_out, err[0] != '\0' ? err : "tinyasr_load_file failed");
        return 0;
    }
    return (jlong)(uintptr_t)models;
}

JNIEXPORT void JNICALL
Java_dev_abotmaker_ramblerenhancements_RamblerTinyAsrNative_nativeFreeModels(
    JNIEnv *env, jclass clazz, jlong models_handle) {
    (void)env;
    (void)clazz;
    if (models_handle != 0) {
        tinyasr_free((tinyasr_models *)(uintptr_t)models_handle);
#ifdef M_PURGE
        mallopt(M_PURGE, 0);
#endif
    }
}

JNIEXPORT void JNICALL
Java_dev_abotmaker_ramblerenhancements_RamblerTinyAsrNative_nativeSetThreads(
    JNIEnv *env, jclass clazz, jlong models_handle, jint threads) {
    (void)env;
    (void)clazz;
    if (models_handle != 0 && threads > 0) {
        tinyasr_set_threads((tinyasr_models *)(uintptr_t)models_handle, (uint32_t)threads);
    }
}

JNIEXPORT jobjectArray JNICALL
Java_dev_abotmaker_ramblerenhancements_RamblerTinyAsrNative_nativeModelLanguages(
    JNIEnv *env, jclass clazz, jlong models_handle) {
    (void)clazz;
    jclass str_cls = (*env)->FindClass(env, "java/lang/String");
    if (str_cls == NULL) {
        return NULL;
    }
    if (models_handle == 0) {
        return (*env)->NewObjectArray(env, 0, str_cls, NULL);
    }
    const tinyasr_models *models = (const tinyasr_models *)(uintptr_t)models_handle;
    uint32_t count = tinyasr_lang_count(models);
    jobjectArray result = (*env)->NewObjectArray(env, (jsize)count, str_cls, NULL);
    if (result == NULL) {
        return NULL;
    }
    for (uint32_t i = 0; i < count; i++) {
        const char *code = tinyasr_lang(models, i);
        if (code != NULL) {
            jstring s = (*env)->NewStringUTF(env, code);
            if (s != NULL) {
                (*env)->SetObjectArrayElement(env, result, (jsize)i, s);
                (*env)->DeleteLocalRef(env, s);
            }
        }
    }
    return result;
}

JNIEXPORT jlong JNICALL
Java_dev_abotmaker_ramblerenhancements_RamblerTinyAsrNative_nativeSessionNew(
    JNIEnv *env,
    jclass clazz,
    jlong models_handle,
    jstring j_lang,
    jint beam,
    jboolean low_cpu,
    jobjectArray err_out) {
    (void)clazz;
    if (models_handle == 0 || j_lang == NULL) {
        write_err_out(env, err_out, "modelsHandle and lang must be valid");
        return 0;
    }
    const char *lang = (*env)->GetStringUTFChars(env, j_lang, NULL);
    if (lang == NULL) {
        write_err_out(env, err_out, "failed to read lang string");
        return 0;
    }
    char err[512];
    err[0] = '\0';
    tinyasr_session *session = tinyasr_session_new(
        (const tinyasr_models *)(uintptr_t)models_handle,
        lang,
        NULL,
        beam >= 0 ? (uint32_t)beam : 0,
        low_cpu ? 1 : 0,
        err,
        sizeof(err));
    (*env)->ReleaseStringUTFChars(env, j_lang, lang);
    if (session == NULL) {
        write_err_out(env, err_out, err[0] != '\0' ? err : "tinyasr_session_new failed");
        return 0;
    }
    return (jlong)(uintptr_t)session;
}

JNIEXPORT void JNICALL
Java_dev_abotmaker_ramblerenhancements_RamblerTinyAsrNative_nativeSessionSetContext(
    JNIEnv *env,
    jclass clazz,
    jlong session_handle,
    jstring j_title,
    jstring j_desc,
    jstring j_caption,
    jfloat score) {
    (void)clazz;
    if (session_handle == 0) {
        return;
    }
    const char *title = j_title != NULL ? (*env)->GetStringUTFChars(env, j_title, NULL) : NULL;
    const char *desc = j_desc != NULL ? (*env)->GetStringUTFChars(env, j_desc, NULL) : NULL;
    const char *caption = j_caption != NULL ? (*env)->GetStringUTFChars(env, j_caption, NULL) : NULL;
    tinyasr_session_set_context(
        (tinyasr_session *)(uintptr_t)session_handle, title, desc, caption, (float)score);
    if (title != NULL) (*env)->ReleaseStringUTFChars(env, j_title, title);
    if (desc != NULL) (*env)->ReleaseStringUTFChars(env, j_desc, desc);
    if (caption != NULL) (*env)->ReleaseStringUTFChars(env, j_caption, caption);
}

JNIEXPORT jstring JNICALL
Java_dev_abotmaker_ramblerenhancements_RamblerTinyAsrNative_nativeSessionPush(
    JNIEnv *env, jclass clazz, jlong session_handle, jfloatArray j_pcm, jint offset, jint length) {
    (void)clazz;
    if (session_handle == 0 || j_pcm == NULL || offset < 0 || length <= 0) {
        return NULL;
    }
    jsize total = (*env)->GetArrayLength(env, j_pcm);
    if (offset > total || length > total - offset) {
        return NULL;
    }
    jfloat *buf = (*env)->GetFloatArrayElements(env, j_pcm, NULL);
    if (buf == NULL) {
        return NULL;
    }
    const char *json = tinyasr_session_push(
        (tinyasr_session *)(uintptr_t)session_handle, buf + offset, (size_t)length);
    (*env)->ReleaseFloatArrayElements(env, j_pcm, buf, JNI_ABORT);
    return json != NULL ? (*env)->NewStringUTF(env, json) : NULL;
}

JNIEXPORT jstring JNICALL
Java_dev_abotmaker_ramblerenhancements_RamblerTinyAsrNative_nativeSessionFinish(
    JNIEnv *env, jclass clazz, jlong session_handle) {
    (void)clazz;
    if (session_handle == 0) {
        return NULL;
    }
    const char *json = tinyasr_session_finish((tinyasr_session *)(uintptr_t)session_handle);
    return json != NULL ? (*env)->NewStringUTF(env, json) : NULL;
}

JNIEXPORT void JNICALL
Java_dev_abotmaker_ramblerenhancements_RamblerTinyAsrNative_nativeSessionFree(
    JNIEnv *env, jclass clazz, jlong session_handle) {
    (void)env;
    (void)clazz;
    if (session_handle != 0) {
        tinyasr_session_free((tinyasr_session *)(uintptr_t)session_handle);
    }
}
