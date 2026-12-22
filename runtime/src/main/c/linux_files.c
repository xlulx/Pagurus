// SPDX-License-Identifier: GPL-3.0-or-later
//
// File calls on open folders. See runtime/src/main/kotlin/LinuxFiles.kt. Calls that fail return -errno.

#define _GNU_SOURCE

#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <jni.h>
#include <limits.h>
#include <linux/fs.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <unistd.h>

#ifdef __ANDROID__
#include <android/api-level.h>
#endif

#define NATIVE(result, name) \
    JNIEXPORT result JNICALL Java_io_github_xlulx_pagurus_runtime_NativeFiles_##name

// NUL-terminated in [path]; false with errno for one that no file can have.
static int read_path(JNIEnv *env, jbyteArray from, char path[PATH_MAX]) {
    jsize length = (*env)->GetArrayLength(env, from);
    if (length >= PATH_MAX) {
        errno = ENAMETOOLONG;
        return 0;
    }
    (*env)->GetByteArrayRegion(env, from, 0, length, (jbyte *) path);
    path[length] = '\0';
    if (strlen(path) != (size_t) length) {
        errno = EINVAL;
        return 0;
    }
    return 1;
}

static void descriptor_path(char path[32], int fd) {
    snprintf(path, 32, "/proc/self/fd/%d", fd);
}

NATIVE(jint, pin)(JNIEnv *env, jobject thiz, jint folder, jbyteArray name) {
    (void) thiz;
    char path[PATH_MAX];
    if (!read_path(env, name, path)) return -errno;
    int fd = openat(folder < 0 ? AT_FDCWD : folder, path, O_PATH | O_NOFOLLOW | O_CLOEXEC);
    return fd < 0 ? -errno : fd;
}

NATIVE(void, close)(JNIEnv *env, jobject thiz, jint fd) {
    (void) env;
    (void) thiz;
    close(fd);
}

NATIVE(jint, status)(JNIEnv *env, jobject thiz, jint fd, jlongArray into) {
    (void) thiz;
    struct stat st;
    if (fstat(fd, &st) != 0) return -errno;
    jlong values[5] = {
        (jlong) (st.st_mode & S_IFMT), (jlong) st.st_dev, (jlong) st.st_ino, (jlong) st.st_size,
        (jlong) st.st_mtim.tv_sec * 1000 + st.st_mtim.tv_nsec / 1000000,
    };
    (*env)->SetLongArrayRegion(env, into, 0, 5, values);
    return 0;
}

NATIVE(jlong, generation)(JNIEnv *env, jobject thiz, jint fd) {
    (void) env;
    (void) thiz;
    struct stat st;
    if (fstat(fd, &st) != 0) return -errno;
    // Opening anything else could block or act on a device.
    if (!S_ISREG(st.st_mode) && !S_ISDIR(st.st_mode)) return -EINVAL;
    char path[32];
    descriptor_path(path, fd);
    int readable = open(path, O_RDONLY | O_NONBLOCK | O_CLOEXEC);
    if (readable < 0) return -errno;
    // The kernel writes an int whatever size the request number says.
    unsigned int generation = 0;
    jlong result = ioctl(readable, FS_IOC_GETVERSION, &generation) == 0 ? (jlong) generation : -errno;
    close(readable);
    return result;
}

NATIVE(jbyteArray, readLink)(JNIEnv *env, jobject thiz, jint fd) {
    (void) thiz;
    char target[PATH_MAX];
    ssize_t length = readlinkat(fd, "", target, sizeof(target));
    if (length < 0 || length == sizeof(target)) return NULL;
    jbyteArray result = (*env)->NewByteArray(env, (jsize) length);
    if (result != NULL) (*env)->SetByteArrayRegion(env, result, 0, (jsize) length, (const jbyte *) target);
    return result;
}

// Each name followed by a NUL; as bytes, since Linux names need not be UTF-8.
NATIVE(jbyteArray, names)(JNIEnv *env, jobject thiz, jint fd) {
    (void) thiz;
    char path[32];
    descriptor_path(path, fd);
    DIR *folder = opendir(path);
    if (folder == NULL) return NULL;
    char *names = NULL;
    size_t length = 0;
    size_t space = 0;
    int failed = 0;
    for (;;) {
        errno = 0;
        struct dirent *entry = readdir(folder);
        if (entry == NULL) {
            failed = errno != 0;
            break;
        }
        if (strcmp(entry->d_name, ".") == 0 || strcmp(entry->d_name, "..") == 0) continue;
        size_t added = strlen(entry->d_name) + 1;
        if (length + added > space) {
            space = (space + added) * 2;
            char *grown = realloc(names, space);
            if (grown == NULL || space > INT_MAX) {
                if (grown != NULL) names = grown;
                failed = 1;
                break;
            }
            names = grown;
        }
        memcpy(names + length, entry->d_name, added);
        length += added;
    }
    closedir(folder);
    jbyteArray result = failed ? NULL : (*env)->NewByteArray(env, (jsize) length);
    if (result != NULL && length > 0) (*env)->SetByteArrayRegion(env, result, 0, (jsize) length, (const jbyte *) names);
    free(names);
    return result;
}

// Modes are set again after creating: Android gives app processes umask 077.
NATIVE(jint, createFile)(JNIEnv *env, jobject thiz, jint folder, jbyteArray name, jint mode) {
    (void) thiz;
    char path[PATH_MAX];
    if (!read_path(env, name, path)) return -errno;
    int fd = openat(folder, path, O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW | O_CLOEXEC, (mode_t) mode);
    if (fd < 0) return -errno;
    if (fchmod(fd, (mode_t) mode) == 0) return fd;
    int error = errno;
    close(fd);
    return -error;
}

NATIVE(jint, createFolder)(JNIEnv *env, jobject thiz, jint folder, jbyteArray name, jint mode) {
    (void) thiz;
    char path[PATH_MAX];
    if (!read_path(env, name, path)) return -errno;
    if (mkdirat(folder, path, (mode_t) mode) != 0) return -errno;
    int fd = openat(folder, path, O_PATH | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
    if (fd >= 0) {
        char opened[32];
        descriptor_path(opened, fd);
        if (chmod(opened, (mode_t) mode) == 0) return fd;
    }
    int error = errno;
    if (fd >= 0) close(fd);
    // Only an empty folder goes, whatever took the name since.
    unlinkat(folder, path, AT_REMOVEDIR);
    return -error;
}

// [name] must be one nothing else uses: when the link cannot be opened, what is at its name is removed.
NATIVE(jint, createLink)(JNIEnv *env, jobject thiz, jint folder, jbyteArray name, jbyteArray target) {
    (void) thiz;
    char path[PATH_MAX];
    char target_path[PATH_MAX];
    if (!read_path(env, name, path) || !read_path(env, target, target_path)) return -errno;
    if (symlinkat(target_path, folder, path) != 0) return -errno;
    int fd = openat(folder, path, O_PATH | O_NOFOLLOW | O_CLOEXEC);
    if (fd >= 0) return fd;
    int error = errno;
    unlinkat(folder, path, 0);
    return -error;
}

NATIVE(jint, remove)(JNIEnv *env, jobject thiz, jint folder, jbyteArray name, jboolean is_folder) {
    (void) thiz;
    char path[PATH_MAX];
    if (!read_path(env, name, path)) return -errno;
    return unlinkat(folder, path, is_folder ? AT_REMOVEDIR : 0) == 0 ? 0 : -errno;
}

static int rename_into_free_name(int from_folder, const char *from, int to_folder, const char *to) {
#ifdef __ANDROID__
    // Before Android 11 the app's seccomp filter may end the process for this call.
    int allowed = android_get_device_api_level() >= 30;
#else
    int allowed = 1;
#endif
    if (allowed) {
        if (syscall(SYS_renameat2, from_folder, from, to_folder, to, RENAME_NOREPLACE) == 0) return 0;
        // File systems without the flag say EINVAL, as does moving a folder into itself.
        if (errno != EINVAL && errno != ENOSYS) return -1;
    }
    struct stat st;
    if (fstatat(to_folder, to, &st, AT_SYMLINK_NOFOLLOW) == 0) {
        errno = EEXIST;
        return -1;
    }
    if (errno != ENOENT) return -1;
    return renameat(from_folder, from, to_folder, to);
}

NATIVE(jint, rename)(JNIEnv *env, jobject thiz, jint from_folder, jbyteArray from, jint to_folder, jbyteArray to,
                     jboolean replace) {
    (void) thiz;
    char from_path[PATH_MAX];
    char to_path[PATH_MAX];
    if (!read_path(env, from, from_path) || !read_path(env, to, to_path)) return -errno;
    int result = replace ? renameat(from_folder, from_path, to_folder, to_path)
                         : rename_into_free_name(from_folder, from_path, to_folder, to_path);
    return result == 0 ? 0 : -errno;
}
