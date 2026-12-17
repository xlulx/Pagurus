// SPDX-License-Identifier: GPL-3.0-or-later
// Runs the desktop compositor with a stub renderer, for real clients to connect to (test_compositor.py), and prints
// the size of what it would draw when that changes. Usage: compositor_serve RUNTIME_DIR SECONDS [WIDTH HEIGHT SCALE]
// (RUNTIME_DIR holds keymap.xkb; the output is 800x600 at scale 2 unless given). Lines on its input type into the
// desktop: "text MODIFIERS TEXT", "key MODIFIERS CODE [FIELD]", "commit FIELD TEXT" or "compose FIELD TEXT" (into
// a text field); "reader" prints the reader. It prints "field READER ACTIVE FIELD HINT PURPOSE" as text fields get and
// lose the focus.
#define _GNU_SOURCE
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#include "compositor.h"

struct comp_texture {
    int width, height;
};

static int stub_upload(void *data, struct comp_texture **texture, const void *pixels, int width, int height,
                       int stride, uint32_t format) {
    if (!*texture) *texture = calloc(1, sizeof(**texture));
    if (!*texture) return -1;
    (*texture)->width = width;
    (*texture)->height = height;
    return 0;
}

static void stub_destroy(void *data, struct comp_texture *texture) { free(texture); }

static int g_last_width, g_last_height;

/* The largest texture drawn: a nested desktop's output. */
static int stub_draw(void *data, const struct comp_draw_item *items, int count) {
    int width = 0, height = 0;
    for (int i = 0; i < count; i++) {
        if (items[i].texture->width * items[i].texture->height > width * height) {
            width = items[i].texture->width;
            height = items[i].texture->height;
        }
    }
    if (width != g_last_width || height != g_last_height) {
        printf("texture %dx%d\n", width, height);
        fflush(stdout);
        g_last_width = width;
        g_last_height = height;
    }
    return 1;
}

static const struct comp_renderer stub_renderer = {.upload = stub_upload, .destroy = stub_destroy, .draw = stub_draw};

static void log_line(const char *message) { fprintf(stderr, "compositor: %s\n", message); }

static void on_ready(void) {
    printf("ready\n");
    fflush(stdout);
}

static void on_text_field(uint32_t reader, int active, uint32_t field, uint32_t hint, uint32_t purpose) {
    printf("field %u %d %u %u %u\n", reader, active, field, hint, purpose);
    fflush(stdout);
}

static void on_surrounding(uint32_t reader, uint32_t field, uint32_t cursor, uint32_t anchor, const char *utf8,
                           size_t length) {
    printf("surrounding %u %u %u %u %.*s\n", reader, field, cursor, anchor, (int)length, utf8);
    fflush(stdout);
}

static void *stop_later(void *arg) {
    sleep((unsigned)(long)arg);
    comp_stop();
    return NULL;
}

static void *type_input(void *arg) {
    static char line[65536];
    while (fgets(line, sizeof(line), stdin)) {
        line[strcspn(line, "\n")] = 0;
        unsigned modifiers, code, field;
        int at = 0;
        uint32_t reader = comp_typing_reader();
        if (sscanf(line, "text %u %n", &modifiers, &at) == 1 && at > 0)
            comp_type_text(reader, modifiers, line + at, strlen(line + at));
        else if (sscanf(line, "key %u %u %u", &modifiers, &code, &field) == 3)
            comp_type_field_key(reader, field, modifiers, code);
        else if (sscanf(line, "key %u %u", &modifiers, &code) == 2)
            comp_type_key(reader, modifiers, code);
        else if (sscanf(line, "commit %u %n", &code, &at) == 1 && at > 0)
            comp_type_field_text(reader, code, 1, line + at, strlen(line + at));
        else if (sscanf(line, "compose %u%n", &code, &at) == 1 && at > 0) {
            const char *text = line + at + (line[at] == ' ');
            comp_type_field_text(reader, code, 0, text, strlen(text));
        }
        else if (strcmp(line, "reader") == 0) {
            printf("reader %u\n", reader);
            fflush(stdout);
        }
    }
    return NULL;
}

int main(int argc, char **argv) {
    if (argc != 3 && argc != 6) return 2;
    pthread_t thread, typing;
    pthread_create(&thread, NULL, stop_later, (void *)(long)atoi(argv[2]));
    pthread_create(&typing, NULL, type_input, NULL);
    pthread_detach(typing);
    struct comp_config config = {
        .runtime_dir = argv[1],
        .socket_name = "wayland-0",
        .desktop_socket_name = "wayland-desktop",
        .input_socket_name = "pagurus-input",
        .renderer = &stub_renderer,
        .log = log_line,
        .width = argc == 6 ? atoi(argv[3]) : 800,
        .height = argc == 6 ? atoi(argv[4]) : 600,
        .scale = argc == 6 ? atoi(argv[5]) : 2,
        .refresh_mhz = 60000,
        .ready = on_ready,
        .text_field = on_text_field,
        .surrounding = on_surrounding,
    };
    return comp_run(&config) == 0 ? 0 : 1;
}
