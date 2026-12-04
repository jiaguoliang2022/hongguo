// SPDX-License-Identifier: LGPL-2.1-or-later
// Minimal JNI bridge for libmpv used by 唐三果's optional MPV playback engine.
#include <jni.h>
#include <android/log.h>
#include <EGL/egl.h>
#include <GLES2/gl2.h>
#include <stdint.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include <dlfcn.h>
#include <mpv/client.h>
#include <mpv/render.h>
#include <mpv/render_gl.h>

#define TAG "MpvJni"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

extern int av_jni_set_java_vm(JavaVM *vm, void *reserved);

typedef struct MpvState {
    mpv_handle *mpv;
    mpv_render_context *render;
    JavaVM *vm;
    jobject listener;          // global ref
    jmethodID on_event;
    jmethodID on_render;
    int events_running;
    int destroyed;
} MpvState;

static MpvState *states[64];

static MpvState *find_state(jlong handle) {
    for (int i = 0; i < 64; i++) if (states[i] && (jlong)(intptr_t)states[i] == handle) return states[i];
    return NULL;
}
static void register_state(MpvState *s, jlong *out) {
    for (int i = 0; i < 64; i++) if (!states[i]) { states[i] = s; *out = (jlong)(intptr_t)s; return; }
    *out = 0;
}
static void unregister_state(MpvState *s) {
    for (int i = 0; i < 64; i++) if (states[i] == s) { states[i] = NULL; return; }
}

static void dispatch_event(MpvState *s, const char *name, const char *value) {
    if (!s->listener || !s->on_event) return;
    JNIEnv *env = NULL;
    int attached = 0;
    if ((*s->vm)->GetEnv(s->vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) {
        if ((*s->vm)->AttachCurrentThread(s->vm, &env, NULL) != JNI_OK) return;
        attached = 1;
    }
    jstring jname = (*env)->NewStringUTF(env, name ? name : "");
    jstring jvalue = (*env)->NewStringUTF(env, value ? value : "");
    (*env)->CallVoidMethod(env, s->listener, s->on_event, jname, jvalue);
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    (*env)->DeleteLocalRef(env, jname);
    (*env)->DeleteLocalRef(env, jvalue);
    if (attached) (*s->vm)->DetachCurrentThread(s->vm);
}

static void on_render_update(void *ctx) {
    MpvState *s = (MpvState *)ctx;
    if (!s->listener || !s->on_render) return;
    JNIEnv *env = NULL;
    int attached = 0;
    if ((*s->vm)->GetEnv(s->vm, (void **)&env, JNI_VERSION_1_6) != JNI_OK) {
        if ((*s->vm)->AttachCurrentThread(s->vm, &env, NULL) != JNI_OK) return;
        attached = 1;
    }
    (*env)->CallVoidMethod(env, s->listener, s->on_render);
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
    if (attached) (*s->vm)->DetachCurrentThread(s->vm);
}

static void *event_thread(void *arg) {
    MpvState *s = (MpvState *)arg;
    while (s->events_running) {
        mpv_event *ev = mpv_wait_event(s->mpv, -1);
        if (!ev) continue;
        if (ev->event_id == MPV_EVENT_NONE) continue;
        if (ev->event_id == MPV_EVENT_SHUTDOWN) break;
        if (ev->event_id == MPV_EVENT_PROPERTY_CHANGE) {
            mpv_event_property *p = (mpv_event_property *)ev->data;
            const char *name = p->name ? p->name : "";
            char *v = mpv_get_property_string(s->mpv, name);
            dispatch_event(s, name, v ? v : "");
            mpv_free(v);
        } else if (ev->event_id == MPV_EVENT_FILE_LOADED) {
            dispatch_event(s, "file-loaded", "1");
        } else if (ev->event_id == MPV_EVENT_END_FILE) {
            mpv_event_end_file *e = (mpv_event_end_file *)ev->data;
            char buf[32];
            snprintf(buf, sizeof(buf), "%d", e ? e->reason : -1);
            dispatch_event(s, "end-file", buf);
        } else if (ev->event_id == MPV_EVENT_LOG_MESSAGE) {
            mpv_event_log_message *m = (mpv_event_log_message *)ev->data;
            LOGI("[%s] %s", m->prefix ? m->prefix : "", m->text ? m->text : "");
        }
    }
    return NULL;
}

static void *get_proc_address(void *ctx, const char *name) {
    (void)ctx;
    void *p = (void *)eglGetProcAddress(name);
    return p;
}

JNIEXPORT jlong JNICALL
Java_com_hongguotv_nativeapp_mpv_MpvNative_nativeCreate(JNIEnv *env, jclass clz) {
    (void)clz;
    JavaVM *jvm = NULL;
    (*env)->GetJavaVM(env, &jvm);
    if (jvm) { av_jni_set_java_vm(jvm, NULL); LOGI("registered JavaVM with libmpv"); }
    mpv_handle *h = mpv_create();
    if (!h) return 0;
    mpv_set_option_string(h, "vo", "libmpv");
    mpv_set_option_string(h, "gpu-api", "opengl");
    mpv_set_option_string(h, "opengl-es", "yes");
    mpv_set_option_string(h, "ao", "audiotrack");
    mpv_set_option_string(h, "audio-channels", "stereo");
    mpv_set_option_string(h, "idle", "yes");
    mpv_set_option_string(h, "keep-open", "yes");
    mpv_set_option_string(h, "config", "no");
    mpv_set_option_string(h, "terminal", "no");
    mpv_set_option_string(h, "input-default-bindings", "no");
    mpv_set_option_string(h, "input-vo-keyboard", "no");
    mpv_set_option_string(h, "osc", "no");
    mpv_set_option_string(h, "hwdec", "no");
    mpv_set_option_string(h, "msg-level", "all=warn");
    if (mpv_initialize(h) < 0) { mpv_terminate_destroy(h); return 0; }

    MpvState *s = (MpvState *)calloc(1, sizeof(MpvState));
    s->mpv = h;
    s->vm = NULL;
    (*env)->GetJavaVM(env, &s->vm);
    jlong handle = 0;
    register_state(s, &handle);
    if (!handle) { mpv_terminate_destroy(h); free(s); return 0; }
    LOGI("created handle=%lld", (long long)handle);
    return handle;
}

JNIEXPORT void JNICALL
Java_com_hongguotv_nativeapp_mpv_MpvNative_nativeDestroy(JNIEnv *env, jclass clz, jlong handle) {
    (void)env; (void)clz;
    MpvState *s = find_state(handle);
    if (!s) return;
    s->events_running = 0;
    if (s->render) {
        mpv_render_context_set_update_callback(s->render, NULL, NULL);
        mpv_render_context_free(s->render);
        s->render = NULL;
    }
    if (s->mpv) { mpv_terminate_destroy(s->mpv); s->mpv = NULL; }
    if (s->listener) { (*env)->DeleteGlobalRef(env, s->listener); s->listener = NULL; }
    unregister_state(s);
    free(s);
}

JNIEXPORT jint JNICALL
Java_com_hongguotv_nativeapp_mpv_MpvNative_nativeCommand(JNIEnv *env, jclass clz, jlong handle, jobjectArray args) {
    (void)clz;
    MpvState *s = find_state(handle);
    if (!s || !s->mpv || !args) return -1;
    jsize n = (*env)->GetArrayLength(env, args);
    if (n <= 0) return -1;
    const char **argv = (const char **)calloc((size_t)n + 1, sizeof(char *));
    if (!argv) return -1;
    for (jsize i = 0; i < n; i++) {
        jstring js = (jstring)(*env)->GetObjectArrayElement(env, args, i);
        argv[i] = js ? (*env)->GetStringUTFChars(env, js, NULL) : NULL;
    }
    int rc = mpv_command(s->mpv, argv);
    for (jsize i = 0; i < n; i++) {
        jstring js = (jstring)(*env)->GetObjectArrayElement(env, args, i);
        if (js && argv[i]) (*env)->ReleaseStringUTFChars(env, js, argv[i]);
    }
    free(argv);
    return rc;
}

JNIEXPORT void JNICALL
Java_com_hongguotv_nativeapp_mpv_MpvNative_nativeSetOption(JNIEnv *env, jclass clz, jlong handle, jstring name, jstring value) {
    (void)clz;
    MpvState *s = find_state(handle);
    if (!s || !s->mpv || !name || !value) return;
    const char *n = (*env)->GetStringUTFChars(env, name, NULL);
    const char *v = (*env)->GetStringUTFChars(env, value, NULL);
    mpv_set_option_string(s->mpv, n, v);
    (*env)->ReleaseStringUTFChars(env, name, n);
    (*env)->ReleaseStringUTFChars(env, value, v);
}

JNIEXPORT jstring JNICALL
Java_com_hongguotv_nativeapp_mpv_MpvNative_nativeGetString(JNIEnv *env, jclass clz, jlong handle, jstring name) {
    (void)clz;
    MpvState *s = find_state(handle);
    if (!s || !s->mpv || !name) return NULL;
    const char *n = (*env)->GetStringUTFChars(env, name, NULL);
    char *v = mpv_get_property_string(s->mpv, n);
    (*env)->ReleaseStringUTFChars(env, name, n);
    if (!v) return NULL;
    jstring out = (*env)->NewStringUTF(env, v);
    mpv_free(v);
    return out;
}

JNIEXPORT void JNICALL
Java_com_hongguotv_nativeapp_mpv_MpvNative_nativeStartEvents(JNIEnv *env, jclass clz, jlong handle, jobject listener) {
    (void)clz;
    MpvState *s = find_state(handle);
    if (!s || !s->mpv || !listener) return;
    jclass c = (*env)->GetObjectClass(env, listener);
    s->on_event = (*env)->GetMethodID(env, c, "onMpvEvent", "(Ljava/lang/String;Ljava/lang/String;)V");
    s->on_render = (*env)->GetMethodID(env, c, "onMpvRenderUpdate", "()V");
    s->listener = (*env)->NewGlobalRef(env, listener);
    const char *props[] = {"time-pos", "duration", "pause", "eof-reached", "core-idle",
                           "cache-buffering-state", "demuxer-cache-time", "video-params",
                           "media-title", "seekable", "width", "height"};
    for (size_t i = 0; i < sizeof(props)/sizeof(props[0]); i++) {
        mpv_observe_property(s->mpv, 0, props[i], MPV_FORMAT_NONE);
    }
    s->events_running = 1;
    pthread_t th;
    pthread_create(&th, NULL, event_thread, s);
    pthread_detach(th);
}

JNIEXPORT jint JNICALL
Java_com_hongguotv_nativeapp_mpv_MpvNative_nativeRenderInit(JNIEnv *env, jclass clz, jlong handle) {
    (void)clz;
    MpvState *s = find_state(handle);
    if (!s || !s->mpv) return -1;
    mpv_opengl_init_params gl_init = { get_proc_address, NULL };
    int advanced = 1;
    mpv_render_param params[] = {
        { MPV_RENDER_PARAM_API_TYPE, (void *)MPV_RENDER_API_TYPE_OPENGL },
        { MPV_RENDER_PARAM_OPENGL_INIT_PARAMS, &gl_init },
        { MPV_RENDER_PARAM_ADVANCED_CONTROL, &advanced },
        { MPV_RENDER_PARAM_INVALID, NULL },
    };
    int rc = mpv_render_context_create(&s->render, s->mpv, params);
    if (rc < 0) { LOGE("render_context_create failed %d", rc); return rc; }
    mpv_render_context_set_update_callback(s->render, on_render_update, s);
    LOGI("render context ready");
    return 0;
}

JNIEXPORT void JNICALL
Java_com_hongguotv_nativeapp_mpv_MpvNative_nativeRenderFrame(JNIEnv *env, jclass clz, jlong handle, jint width, jint height) {
    (void)env; (void)clz;
    MpvState *s = find_state(handle);
    if (!s || !s->render) return;
    mpv_opengl_fbo fbo = { 0, width, height, 0 };
    int flip = 1;
    mpv_render_param params[] = {
        { MPV_RENDER_PARAM_OPENGL_FBO, &fbo },
        { MPV_RENDER_PARAM_FLIP_Y, &flip },
        { MPV_RENDER_PARAM_INVALID, NULL },
    };
    mpv_render_context_render(s->render, params);
}

JNIEXPORT void JNICALL
Java_com_hongguotv_nativeapp_mpv_MpvNative_nativeRenderDestroy(JNIEnv *env, jclass clz, jlong handle) {
    (void)env; (void)clz;
    MpvState *s = find_state(handle);
    if (!s || !s->render) return;
    mpv_render_context_set_update_callback(s->render, NULL, NULL);
    mpv_render_context_free(s->render);
    s->render = NULL;
}

