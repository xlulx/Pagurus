// SPDX-License-Identifier: GPL-3.0-or-later
// What the app's on-screen keyboard types, sent to the program that types it into the desktop (pagurus-input,
// which connects to the input socket; the latest one connected gets it), and what it reports of the desktop's text
// fields. Messages are a kind byte, a little-endian 32-bit length and that many bytes. To it: 'T' modifiers then
// UTF-8 text, 'K' modifiers, a key code and maybe a text field's number, 'C' and 'P' a text field's number then UTF-8 text committed into it or
// composed in it. From it: 'F' a field's number, content hint and purpose (it has the focus), 'N' nothing (none has),
// 'S' a field's number, cursor and anchor then the UTF-8 text around the cursor.
#define _GNU_SOURCE
#include <errno.h>
#include <stdatomic.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <unistd.h>

#include "internal.h"

/* Beyond this the reader is stuck and is dropped. Losing an edit must change the reader id: the app then leaves its
 * composition instead of correcting text that never arrived. */
#define PENDING_MAX (1024 * 1024)

static int g_listen_fd = -1, g_fd = -1;
/* Which one g_fd is, counted from 1; 0 without one. Read from other threads. */
static _Atomic uint32_t g_reader;
static uint32_t g_readers;
static struct wl_event_source *g_listen_source, *g_source;
static char *g_pending;
static size_t g_pending_length;
/* What the reader has sent of its next message: the longest is 'S'. */
static char g_received[5 + 12 + COMP_SURROUNDING_MAX];
static size_t g_received_length;
static int g_field_active;
static void (*g_text_field)(uint32_t reader, int active, uint32_t field, uint32_t hint, uint32_t purpose);
static void (*g_surrounding)(uint32_t reader, uint32_t field, uint32_t cursor, uint32_t anchor, const char *utf8,
                             size_t length);

static void tell_field(int active, uint32_t field, uint32_t hint, uint32_t purpose) {
    g_field_active = active;
    if (g_text_field) g_text_field(atomic_load(&g_reader), active, field, hint, purpose);
}

static void drop_reader(void) {
    if (g_field_active) tell_field(0, 0, 0, 0);
    g_received_length = 0;
    atomic_store(&g_reader, 0);
    if (g_source) wl_event_source_remove(g_source);
    g_source = NULL;
    if (g_fd >= 0) close(g_fd);
    g_fd = -1;
    free(g_pending);
    g_pending = NULL;
    g_pending_length = 0;
}

static void flush(void) {
    while (g_pending_length > 0) {
        ssize_t n = send(g_fd, g_pending, g_pending_length, MSG_NOSIGNAL | MSG_DONTWAIT);
        if (n < 0 && errno == EINTR) continue;
        if (n < 0 && (errno == EAGAIN || errno == EWOULDBLOCK)) break;
        if (n <= 0) {
            comp_log("pagurus-input went away: %s", n < 0 ? strerror(errno) : "closed");
            drop_reader();
            return;
        }
        memmove(g_pending, g_pending + n, g_pending_length - (size_t)n);
        g_pending_length -= (size_t)n;
    }
    wl_event_source_fd_update(g_source, WL_EVENT_READABLE | (g_pending_length ? WL_EVENT_WRITABLE : 0));
}

static uint32_t get32(const char *at) {
    uint32_t value = 0;
    for (int i = 0; i < 4; i++) value |= (uint32_t)(unsigned char)at[i] << (8 * i);
    return value;
}

/* Whole messages at the start of g_received, taken out. 0, or -1 on one it does not know. */
static int take_messages(void) {
    while (g_received_length >= 5) {
        uint32_t length = get32(g_received + 1);
        char kind = g_received[0];
        if (!((kind == 'F' && length == 12) || (kind == 'N' && length == 0) ||
              (kind == 'S' && length >= 12 && length <= 12 + COMP_SURROUNDING_MAX)))
            return -1;
        if (g_received_length < 5 + length) break;
        if (kind == 'F') {
            tell_field(1, get32(g_received + 5), get32(g_received + 9), get32(g_received + 13));
        } else if (kind == 'N') {
            tell_field(0, 0, 0, 0);
        } else if (g_surrounding) {
            g_surrounding(atomic_load(&g_reader), get32(g_received + 5), get32(g_received + 9), get32(g_received + 13),
                          g_received + 17, length - 12);
        }
        g_received_length -= 5 + length;
        memmove(g_received, g_received + 5 + length, g_received_length);
    }
    return 0;
}

static int on_reader(int fd, uint32_t mask, void *data) {
    if (mask & WL_EVENT_READABLE) {
        for (;;) {
            ssize_t n = recv(fd, g_received + g_received_length, sizeof(g_received) - g_received_length, MSG_DONTWAIT);
            if (n < 0 && errno == EINTR) continue;
            if (n < 0 && (errno == EAGAIN || errno == EWOULDBLOCK)) break;
            if (n <= 0) {
                drop_reader();
                return 0;
            }
            g_received_length += (size_t)n;
            if (take_messages() != 0) {
                comp_log("pagurus-input sent what it should not: dropped");
                drop_reader();
                return 0;
            }
        }
    }
    if (mask & (WL_EVENT_HANGUP | WL_EVENT_ERROR)) {
        drop_reader();
        return 0;
    }
    if (mask & WL_EVENT_WRITABLE) flush();
    return 0;
}

static int on_connect(int fd, uint32_t mask, void *data) {
    int reader = accept4(fd, NULL, NULL, SOCK_CLOEXEC | SOCK_NONBLOCK);
    if (reader < 0) return 0;
    drop_reader();
    g_source = wl_event_loop_add_fd(wl_display_get_event_loop(g_comp.display), reader, WL_EVENT_READABLE, on_reader,
                                    NULL);
    if (!g_source) {
        close(reader);
        return 0;
    }
    g_fd = reader;
    if (++g_readers == 0) g_readers = 1;
    atomic_store(&g_reader, g_readers);
    comp_log("pagurus-input connected");
    return 0;
}

int input_init(struct wl_event_loop *loop, int listen_fd,
               void (*text_field)(uint32_t reader, int active, uint32_t field, uint32_t hint, uint32_t purpose),
               void (*surrounding)(uint32_t reader, uint32_t field, uint32_t cursor, uint32_t anchor,
                                   const char *utf8, size_t length)) {
    g_text_field = text_field;
    g_surrounding = surrounding;
    g_listen_source = wl_event_loop_add_fd(loop, listen_fd, WL_EVENT_READABLE, on_connect, NULL);
    if (!g_listen_source) return -1;
    g_listen_fd = listen_fd;
    return 0;
}

void input_finish(void) {
    drop_reader();
    if (g_listen_source) wl_event_source_remove(g_listen_source);
    g_listen_source = NULL;
    if (g_listen_fd >= 0) close(g_listen_fd);
    g_listen_fd = -1;
}

static void put32(char *at, uint32_t value) {
    for (int i = 0; i < 4; i++) at[i] = (char)(value >> (8 * i));
}

uint32_t input_reader(void) { return atomic_load(&g_reader); }

static void send_message(uint32_t reader, char kind, uint32_t modifiers, const char *body, size_t length) {
    if (g_fd < 0) {
        comp_log("typed while pagurus-input is not connected");
        return;
    }
    if (reader != atomic_load(&g_reader)) {
        comp_log("typed for a pagurus-input that is gone: dropped");
        return;
    }
    size_t size = 9 + length;
    if (length > PENDING_MAX || g_pending_length + size > PENDING_MAX) {
        comp_log("pagurus-input is not reading: dropped");
        drop_reader();
        return;
    }
    char *pending = realloc(g_pending, g_pending_length + size);
    if (!pending) {
        drop_reader();
        return;
    }
    g_pending = pending;
    char *at = g_pending + g_pending_length;
    at[0] = kind;
    put32(at + 1, (uint32_t)(4 + length));
    put32(at + 5, modifiers);
    memcpy(at + 9, body, length);
    g_pending_length += size;
    flush();
}

void input_type_text(uint32_t reader, uint32_t modifiers, const char *utf8, size_t length) {
    if (length > 0) send_message(reader, 'T', modifiers, utf8, length);
}

void input_field_text(uint32_t reader, uint32_t field, int committed, const char *utf8, size_t length) {
    send_message(reader, committed ? 'C' : 'P', field, utf8, length);
}

void input_type_key(uint32_t reader, uint32_t field, uint32_t modifiers, uint32_t key) {
    char body[8];
    put32(body, key);
    put32(body + 4, field);
    send_message(reader, 'K', modifiers, body, field ? 8 : 4);
}
