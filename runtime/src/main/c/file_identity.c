// SPDX-License-Identifier: GPL-3.0-or-later
//
// A file's inode and generation. See runtime/src/main/kotlin/FileIdentity.kt.

#define _POSIX_C_SOURCE 200809L

#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <linux/fs.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/stat.h>
#include <unistd.h>

static jlongArray identity(JNIEnv *env, const struct stat *st, int fd) {
    // The kernel writes an int whatever size the request number says.
    unsigned int generation = 0;
    if (fd >= 0 && ioctl(fd, FS_IOC_GETVERSION, &generation) != 0) generation = 0;
    jlongArray result = (*env)->NewLongArray(env, 2);
    if (result == NULL) return NULL;
    jlong values[2] = {(jlong) st->st_ino, (jlong) generation};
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
    struct stat st;
    if (strlen(name) == (size_t) length) {
        // Never blocks on a pipe, nor follows a link that took the entry's place.
        int fd = open(name, O_RDONLY | O_NOFOLLOW | O_NONBLOCK | O_CLOEXEC | O_NOCTTY);
        if (fd >= 0) {
            if (fstat(fd, &st) == 0) result = identity(env, &st, fd);
            close(fd);
        } else if ((errno == EACCES || errno == EPERM || errno == ENXIO) && lstat(name, &st) == 0 &&
                   !S_ISLNK(st.st_mode)) {
            result = identity(env, &st, -1);
        }
    }
    free(name);
    return result;
}

JNIEXPORT jlongArray JNICALL
Java_io_github_xlulx_pagurus_runtime_NativeFileIdentities_nativeOfDescriptor(JNIEnv *env, jobject thiz, jint fd) {
    (void) thiz;
    struct stat st;
    if (fstat(fd, &st) != 0) return NULL;
    return identity(env, &st, fd);
}
