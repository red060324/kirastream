#include <jni.h>
#include <pthread.h>
#include <stdint.h>
#include <stdlib.h>

typedef void (*KiraRemoteCommandCallback)(int64_t handleId, int32_t cmdCode, int64_t posMs);

extern int32_t kira_macos_bridge_version(void);
extern int64_t kira_macos_appkit_ping_async(void);
extern int32_t kira_macos_active_handle_count(void);
extern int64_t kira_nowplaying_create(KiraRemoteCommandCallback callback);
extern void kira_nowplaying_update_metadata(
    int64_t handleId,
    const char* title,
    const char* subtitle,
    const char* album,
    double durationSec
);
extern void kira_nowplaying_update_state(
    int64_t handleId,
    int32_t stateCode,
    double positionSec,
    double durationSec,
    double rate
);
extern void kira_nowplaying_clear(int32_t flushTimeoutMs);
extern void kira_nowplaying_dispatch_command(int64_t handleId, int32_t cmdCode, int64_t posMs);
extern void kira_nowplaying_destroy(int64_t handleId);

typedef struct JniHandleSlot {
    int64_t handleId;
    jobject globalRef;
    jmethodID methodId;
    int alive;
    int inFlight;
    struct JniHandleSlot* next;
} JniHandleSlot;

static JavaVM* g_vm = NULL;
static pthread_mutex_t g_slot_mutex = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t g_slot_cond = PTHREAD_COND_INITIALIZER;
static JniHandleSlot* g_slots = NULL;

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* reserved) {
    (void)reserved;
    g_vm = vm;
    return JNI_VERSION_1_8;
}

static JniHandleSlot* find_slot_locked(int64_t handleId) {
    JniHandleSlot* cur = g_slots;
    while (cur != NULL) {
        if (cur->handleId == handleId) return cur;
        cur = cur->next;
    }
    return NULL;
}

static void on_swift_remote_command(int64_t handleId, int32_t cmdCode, int64_t posMs) {
    JavaVM* vm = g_vm;
    if (vm == NULL) return;

    jobject targetRef = NULL;
    jmethodID targetMethod = NULL;

    pthread_mutex_lock(&g_slot_mutex);
    JniHandleSlot* slot = find_slot_locked(handleId);
    if (slot != NULL && slot->alive) {
        slot->inFlight++;
        targetRef = slot->globalRef;
        targetMethod = slot->methodId;
    }
    pthread_mutex_unlock(&g_slot_mutex);

    if (targetRef == NULL || targetMethod == NULL) return;

    JNIEnv* env = NULL;
    int didAttach = 0;
    jint envStatus = (*vm)->GetEnv(vm, (void**)&env, JNI_VERSION_1_8);
    if (envStatus == JNI_EDETACHED) {
        if ((*vm)->AttachCurrentThreadAsDaemon(vm, (void**)&env, NULL) == JNI_OK && env != NULL) {
            didAttach = 1;
        } else {
            env = NULL;
        }
    } else if (envStatus != JNI_OK) {
        env = NULL;
    }

    if (env != NULL) {
        (*env)->CallVoidMethod(env, targetRef, targetMethod, (jlong)handleId, (jint)cmdCode, (jlong)posMs);
        if ((*env)->ExceptionCheck(env)) {
            (*env)->ExceptionClear(env);
        }
        if (didAttach) {
            (*vm)->DetachCurrentThread(vm);
        }
    }

    pthread_mutex_lock(&g_slot_mutex);
    slot = find_slot_locked(handleId);
    if (slot != NULL) {
        slot->inFlight--;
        if (slot->inFlight == 0) {
            pthread_cond_broadcast(&g_slot_cond);
        }
    }
    pthread_mutex_unlock(&g_slot_mutex);
}

JNIEXPORT jint JNICALL
Java_io_github_red060324_kirastream_desktop_macos_MacOsNowPlayingJni_nativeBridgeVersion(
    JNIEnv* env, jobject thiz
) {
    (void)env;
    (void)thiz;
    return kira_macos_bridge_version();
}

JNIEXPORT jlong JNICALL
Java_io_github_red060324_kirastream_desktop_macos_MacOsNowPlayingJni_nativeAppKitPingAsync(
    JNIEnv* env, jobject thiz
) {
    (void)env;
    (void)thiz;
    return kira_macos_appkit_ping_async();
}

JNIEXPORT jint JNICALL
Java_io_github_red060324_kirastream_desktop_macos_MacOsNowPlayingJni_nativeActiveHandleCount(
    JNIEnv* env, jobject thiz
) {
    (void)env;
    (void)thiz;
    return kira_macos_active_handle_count();
}

JNIEXPORT jlong JNICALL
Java_io_github_red060324_kirastream_desktop_macos_MacOsNowPlayingJni_nativeCreate(
    JNIEnv* env, jobject thiz, jobject callbackObj
) {
    (void)thiz;
    if (callbackObj == NULL) return 0;
    jclass cls = (*env)->GetObjectClass(env, callbackObj);
    if (cls == NULL) return 0;
    jmethodID mid = (*env)->GetMethodID(env, cls, "onNativeRemoteCommand", "(JIJ)V");
    (*env)->DeleteLocalRef(env, cls);
    if (mid == NULL) {
        if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
        return 0;
    }
    jobject globalRef = (*env)->NewGlobalRef(env, callbackObj);
    if (globalRef == NULL) return 0;

    int64_t handleId = kira_nowplaying_create(on_swift_remote_command);
    if (handleId <= 0) {
        (*env)->DeleteGlobalRef(env, globalRef);
        return 0;
    }

    JniHandleSlot* slot = (JniHandleSlot*)calloc(1, sizeof(JniHandleSlot));
    if (slot == NULL) {
        kira_nowplaying_destroy(handleId);
        (*env)->DeleteGlobalRef(env, globalRef);
        return 0;
    }
    slot->handleId = handleId;
    slot->globalRef = globalRef;
    slot->methodId = mid;
    slot->alive = 1;
    slot->inFlight = 0;

    pthread_mutex_lock(&g_slot_mutex);
    slot->next = g_slots;
    g_slots = slot;
    pthread_mutex_unlock(&g_slot_mutex);

    return (jlong)handleId;
}

JNIEXPORT void JNICALL
Java_io_github_red060324_kirastream_desktop_macos_MacOsNowPlayingJni_nativeUpdateMetadata(
    JNIEnv* env,
    jobject thiz,
    jlong handleId,
    jstring title,
    jstring subtitle,
    jstring album,
    jdouble durationSec
) {
    (void)thiz;
    const char* cTitle = title ? (*env)->GetStringUTFChars(env, title, NULL) : "";
    const char* cSub = subtitle ? (*env)->GetStringUTFChars(env, subtitle, NULL) : "";
    const char* cAlb = album ? (*env)->GetStringUTFChars(env, album, NULL) : "";

    kira_nowplaying_update_metadata((int64_t)handleId, cTitle, cSub, cAlb, (double)durationSec);

    if (title && cTitle) (*env)->ReleaseStringUTFChars(env, title, cTitle);
    if (subtitle && cSub) (*env)->ReleaseStringUTFChars(env, subtitle, cSub);
    if (album && cAlb) (*env)->ReleaseStringUTFChars(env, album, cAlb);
}

JNIEXPORT void JNICALL
Java_io_github_red060324_kirastream_desktop_macos_MacOsNowPlayingJni_nativeUpdatePlaybackState(
    JNIEnv* env,
    jobject thiz,
    jlong handleId,
    jint stateCode,
    jdouble positionSec,
    jdouble durationSec,
    jdouble rate
) {
    (void)env;
    (void)thiz;
    kira_nowplaying_update_state((int64_t)handleId, (int32_t)stateCode, (double)positionSec, (double)durationSec, (double)rate);
}

JNIEXPORT void JNICALL
Java_io_github_red060324_kirastream_desktop_macos_MacOsNowPlayingJni_nativeClear(
    JNIEnv* env, jobject thiz, jint flushTimeoutMs
) {
    (void)env;
    (void)thiz;
    kira_nowplaying_clear((int32_t)flushTimeoutMs);
}

JNIEXPORT void JNICALL
Java_io_github_red060324_kirastream_desktop_macos_MacOsNowPlayingJni_nativeDispatchCommand(
    JNIEnv* env, jobject thiz, jlong handleId, jint cmdCode, jlong posMs
) {
    (void)env;
    (void)thiz;
    kira_nowplaying_dispatch_command((int64_t)handleId, (int32_t)cmdCode, (int64_t)posMs);
}

JNIEXPORT void JNICALL
Java_io_github_red060324_kirastream_desktop_macos_MacOsNowPlayingJni_nativeDestroy(
    JNIEnv* env, jobject thiz, jlong handleId
) {
    (void)thiz;
    // 1. Mark Swift handle dead, drain Swift in-flight calls, and schedule per-handle target removal
    kira_nowplaying_destroy((int64_t)handleId);

    // 2. Mark C slot dead, drain all C/JNI in-flight callbacks, unlink, then DeleteGlobalRef
    jobject refToDelete = NULL;
    JniHandleSlot* slotToFree = NULL;

    pthread_mutex_lock(&g_slot_mutex);
    JniHandleSlot* slot = find_slot_locked((int64_t)handleId);
    if (slot != NULL) {
        slot->alive = 0;
        while (slot->inFlight > 0) {
            pthread_cond_wait(&g_slot_cond, &g_slot_mutex);
        }
        // Unlink from list
        JniHandleSlot** pp = &g_slots;
        while (*pp != NULL) {
            if (*pp == slot) {
                *pp = slot->next;
                break;
            }
            pp = &((*pp)->next);
        }
        refToDelete = slot->globalRef;
        slotToFree = slot;
    }
    pthread_mutex_unlock(&g_slot_mutex);

    if (refToDelete != NULL) {
        (*env)->DeleteGlobalRef(env, refToDelete);
    }
    if (slotToFree != NULL) {
        free(slotToFree);
    }
}
