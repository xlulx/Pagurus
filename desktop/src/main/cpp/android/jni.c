// SPDX-License-Identifier: GPL-3.0-or-later
// io.github.xlulx.pagurus.desktop.Compositor's native methods: the compositor on its own thread, the Vulkan
// renderer, and input from the app.
#include <android/log.h>
#include <android/native_window_jni.h>
#include <jni.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>

#include "compositor.h"
#include "vk_renderer.h"

#define TAG "PagurusDesktop"
#define JNI_METHOD(name) Java_io_github_xlulx_pagurus_desktop_Compositor_##name

static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t g_changed = PTHREAD_COND_INITIALIZER;
/* 0: not running, 1: starting, 2: running. */
static int g_state;

static void log_line(const char *message) { __android_log_write(ANDROID_LOG_INFO, TAG, message); }

static void set_state(int state) {
    pthread_mutex_lock(&g_lock);
    g_state = state;
    pthread_cond_broadcast(&g_changed);
    pthread_mutex_unlock(&g_lock);
}

static void on_ready(void) { set_state(2); }

static JavaVM *g_vm;
static jclass g_compositor;
static jmethodID g_on_text_field, g_on_surrounding;
/* The compositor thread's, once it has called into Java. */
static JNIEnv *g_compositor_env;

/* Compositor.onTextField, on the compositor thread. */
static void on_text_field(uint32_t reader, int active, uint32_t field, uint32_t hint, uint32_t purpose) {
    if (!g_compositor_env && (*g_vm)->AttachCurrentThread(g_vm, &g_compositor_env, NULL) != JNI_OK) {
        g_compositor_env = NULL;
        return;
    }
    JNIEnv *env = g_compositor_env;
    (*env)->CallStaticVoidMethod(env, g_compositor, g_on_text_field, (jint)reader, active ? JNI_TRUE : JNI_FALSE,
                                 (jint)field, (jint)hint, (jint)purpose);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionDescribe(env);
        (*env)->ExceptionClear(env);
    }
}

/* Compositor.onSurrounding, on the compositor thread. */
static void on_surrounding(uint32_t reader, uint32_t field, uint32_t cursor, uint32_t anchor, const char *utf8,
                           size_t length) {
    if (!g_compositor_env && (*g_vm)->AttachCurrentThread(g_vm, &g_compositor_env, NULL) != JNI_OK) {
        g_compositor_env = NULL;
        return;
    }
    JNIEnv *env = g_compositor_env;
    jbyteArray text = (*env)->NewByteArray(env, (jsize)length);
    if (!text) {
        (*env)->ExceptionClear(env);
        return;
    }
    (*env)->SetByteArrayRegion(env, text, 0, (jsize)length, (const jbyte *)utf8);
    (*env)->CallStaticVoidMethod(env, g_compositor, g_on_surrounding, (jint)reader, (jint)field, (jint)cursor,
                                 (jint)anchor, text);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionDescribe(env);
        (*env)->ExceptionClear(env);
    }
    (*env)->DeleteLocalRef(env, text);
}

/* NULL if it could not be copied. */
static char *copy_string(JNIEnv *env, jstring string) {
    const char *chars = (*env)->GetStringUTFChars(env, string, NULL);
    if (!chars) return NULL;
    char *copy = strdup(chars);
    (*env)->ReleaseStringUTFChars(env, string, chars);
    return copy;
}

static void free_config(struct comp_config *config) {
    free((char *)config->runtime_dir);
    free((char *)config->socket_name);
    free((char *)config->desktop_socket_name);
    free((char *)config->input_socket_name);
    free(config);
}

static void *run(void *arg) {
    struct comp_config *config = arg;
    comp_run(config);
    if (g_compositor_env) (*g_vm)->DetachCurrentThread(g_vm);
    g_compositor_env = NULL;
    free_config(config);
    set_state(0);
    return NULL;
}

JNIEXPORT jboolean JNICALL JNI_METHOD(nativeStart)(JNIEnv *env, jobject thiz, jstring runtime_dir, jstring display,
                                                   jstring desktop_display, jstring input_socket, jint width,
                                                   jint height, jint scale, jint refresh_mhz) {
    static const struct comp_renderer *renderer;
    pthread_mutex_lock(&g_lock);
    while (g_state == 1) pthread_cond_wait(&g_changed, &g_lock);
    if (g_state == 2) {
        pthread_mutex_unlock(&g_lock);
        return JNI_TRUE;
    }
    if (!renderer) renderer = vk_renderer_create(log_line);
    if (!g_compositor) {
        (*env)->GetJavaVM(env, &g_vm);
        g_compositor = (*env)->NewGlobalRef(env, (*env)->GetObjectClass(env, thiz));
        g_on_text_field = (*env)->GetStaticMethodID(env, g_compositor, "onTextField", "(IZIII)V");
        if (!g_on_text_field) (*env)->ExceptionClear(env);
        g_on_surrounding = (*env)->GetStaticMethodID(env, g_compositor, "onSurrounding", "(IIII[B)V");
        if (!g_on_surrounding) (*env)->ExceptionClear(env);
    }
    struct comp_config *config = calloc(1, sizeof(*config));
    if (!renderer || !config) {
        free(config);
        pthread_mutex_unlock(&g_lock);
        return JNI_FALSE;
    }
    *config = (struct comp_config){
        .runtime_dir = copy_string(env, runtime_dir), .socket_name = copy_string(env, display),
        .desktop_socket_name = copy_string(env, desktop_display), .input_socket_name = copy_string(env, input_socket),
        .renderer = renderer, .log = log_line,
        .width = width, .height = height, .scale = scale, .refresh_mhz = refresh_mhz, .ready = on_ready,
        .text_field = g_on_text_field ? on_text_field : NULL,
        .surrounding = g_on_surrounding ? on_surrounding : NULL};
    pthread_t thread;
    pthread_attr_t attr;
    pthread_attr_init(&attr);
    pthread_attr_setdetachstate(&attr, PTHREAD_CREATE_DETACHED);
    g_state = 1;
    if (!config->runtime_dir || !config->socket_name || !config->desktop_socket_name || !config->input_socket_name ||
        pthread_create(&thread, &attr, run, config) != 0) {
        g_state = 0;
        free_config(config);
    } else {
        pthread_setname_np(thread, "compositor");
    }
    pthread_attr_destroy(&attr);
    while (g_state == 1) pthread_cond_wait(&g_changed, &g_lock);
    int running = g_state == 2;
    pthread_mutex_unlock(&g_lock);
    return running ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL JNI_METHOD(nativeSetSurface)(JNIEnv *env, jobject thiz, jobject surface) {
    ANativeWindow *window = surface ? ANativeWindow_fromSurface(env, surface) : NULL;
    vk_renderer_set_window(window);
    if (window) ANativeWindow_release(window);
    comp_redraw();
}

JNIEXPORT void JNICALL JNI_METHOD(nativeResize)(JNIEnv *env, jobject thiz, jint width, jint height, jint scale) {
    vk_renderer_set_size(width, height);
    comp_resize(width, height, scale);
}

JNIEXPORT void JNICALL JNI_METHOD(nativeSetDesktopZoom)(JNIEnv *env, jobject thiz, jfloat zoom) {
    comp_set_desktop_zoom(zoom);
}

JNIEXPORT void JNICALL JNI_METHOD(nativePointerMotion)(JNIEnv *env, jobject thiz, jfloat x, jfloat y) {
    comp_pointer_motion(x, y);
}

JNIEXPORT void JNICALL JNI_METHOD(nativePointerButton)(JNIEnv *env, jobject thiz, jint button, jboolean pressed) {
    comp_pointer_button((uint32_t)button, pressed);
}

JNIEXPORT void JNICALL JNI_METHOD(nativePointerAxis)(JNIEnv *env, jobject thiz, jint vertical120, jint horizontal120) {
    comp_pointer_axis(vertical120, horizontal120);
}

JNIEXPORT void JNICALL JNI_METHOD(nativePointerScroll)(JNIEnv *env, jobject thiz, jfloat dx, jfloat dy, jboolean stop) {
    comp_pointer_scroll(dx, dy, stop);
}

JNIEXPORT void JNICALL JNI_METHOD(nativeTouch)(JNIEnv *env, jobject thiz, jint action, jint id, jfloat x, jfloat y) {
    if (action >= COMP_TOUCH_DOWN && action <= COMP_TOUCH_CANCEL) comp_touch((enum comp_touch_action)action, id, x, y);
}

JNIEXPORT void JNICALL JNI_METHOD(nativeKey)(JNIEnv *env, jobject thiz, jint key, jboolean pressed) {
    comp_key((uint32_t)key, pressed);
}

JNIEXPORT jint JNICALL JNI_METHOD(nativeTypingReader)(JNIEnv *env, jobject thiz) { return (jint)comp_typing_reader(); }

JNIEXPORT jboolean JNICALL JNI_METHOD(nativeTypeText)(JNIEnv *env, jobject thiz, jint reader, jint modifiers,
                                                      jbyteArray utf8) {
    jsize length = (*env)->GetArrayLength(env, utf8);
    jbyte *bytes = (*env)->GetByteArrayElements(env, utf8, NULL);
    if (!bytes) return JNI_FALSE;
    int queued = comp_type_text((uint32_t)reader, (uint32_t)modifiers, (const char *)bytes, (size_t)length) == 0;
    (*env)->ReleaseByteArrayElements(env, utf8, bytes, JNI_ABORT);
    return queued ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL JNI_METHOD(nativeTypeFieldText)(JNIEnv *env, jobject thiz, jint reader,
                                                           jint field, jboolean committed, jbyteArray utf8) {
    jsize length = (*env)->GetArrayLength(env, utf8);
    jbyte *bytes = (*env)->GetByteArrayElements(env, utf8, NULL);
    if (!bytes) return JNI_FALSE;
    int queued = comp_type_field_text((uint32_t)reader, (uint32_t)field, committed, (const char *)bytes, (size_t)length) == 0;
    (*env)->ReleaseByteArrayElements(env, utf8, bytes, JNI_ABORT);
    return queued ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL JNI_METHOD(nativeTypeFieldKey)(JNIEnv *env, jobject thiz, jint reader, jint field,
                                                          jint modifiers, jint key) {
    return comp_type_field_key((uint32_t)reader, (uint32_t)field, (uint32_t)modifiers, (uint32_t)key) == 0 ? JNI_TRUE
                                                                                                         : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL JNI_METHOD(nativeTypeKey)(JNIEnv *env, jobject thiz, jint reader, jint modifiers,
                                                     jint key) {
    return comp_type_key((uint32_t)reader, (uint32_t)modifiers, (uint32_t)key) == 0 ? JNI_TRUE : JNI_FALSE;
}
