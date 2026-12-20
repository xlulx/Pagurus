// SPDX-License-Identifier: GPL-3.0-or-later
//
// A file's inode and generation. See runtime/src/main/kotlin/FileIdentity.kt.

#define _POSIX_C_SOURCE 200809L

#include <fcntl.h>
#include <jni.h>
#include <linux/fs.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/stat.h>
#include <unistd.h>

// Only files and folders, and only with their generation: an inode alone is reused.
static jlongArray identity(JNIEnv *env, int fd) {
    struct stat st;
    if (fstat(fd, &st) != 0 || !(S_ISREG(st.st_mode) || S_ISDIR(st.st_mode))) return NULL;
    // The kernel writes an int whatever size the request number says.
    unsigned int generation = 0;
    if (ioctl(fd, FS_IOC_GETVERSION, &generation) != 0) return NULL;
    jlongArray result = (*env)->NewLongArray(env, 2);
    if (result == NULL) return NULL;
    jlong values[2] = {(jlong) st.st_ino, (jlong) generation};
    (*env)->SetLongArrayRegion(env, result, 0, 2, values);
    return result;
}

JNIEXPORT jlongArray JNICALL
Java_io_github_xlulx_pagurus_runtime_NativeFileIdentities_nativeOfPath(JNIEnv *env, jobject thiz, jbyteArray path) {
    (void) thiz;
    jsize length = (*env)->GetArrayLength(env, path);
    char *name = malloc((size_t) length + 1);
    if (name == NULL) return NULL;
    (*env)->GetByteArrayRegion(env, path, 0, length, (jbyte *) name);
    name[length] = '\0';
    jlongArray result = NULL;
    if (strlen(name) == (size_t) length) {
        // Never blocks on a pipe, nor follows a link that took the entry's place.
        int fd = open(name, O_RDONLY | O_NOFOLLOW | O_NONBLOCK | O_CLOEXEC | O_NOCTTY);
        if (fd >= 0) {
            result = identity(env, fd);
            close(fd);
        }
    }
    free(name);
    return result;
}

JNIEXPORT jlongArray JNICALL
Java_io_github_xlulx_pagurus_runtime_NativeFileIdentities_nativeOfDescriptor(JNIEnv *env, jobject thiz, jint fd) {
    (void) thiz;
    return identity(env, fd);
}
