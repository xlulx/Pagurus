// SPDX-License-Identifier: GPL-3.0-or-later
//
// Minimal JNI entry point that shows the NDK build works on a device.
// See runtime/src/main/kotlin/io/github/xlulx/pagurus/runtime/NativeInfo.kt.

#include <jni.h>
#include <stdio.h>
#include <unistd.h>

JNIEXPORT jstring JNICALL
Java_io_github_xlulx_pagurus_runtime_NativeInfo_nativeDescribe(JNIEnv *env, jobject thiz) {
    (void) thiz;
    char text[96];
    snprintf(text, sizeof(text), "native: ok, page size %ld bytes", sysconf(_SC_PAGESIZE));
    return (*env)->NewStringUTF(env, text);
}
