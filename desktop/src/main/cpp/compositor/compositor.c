// SPDX-License-Identifier: GPL-3.0-only
// The compositor's display, socket, output and event loop, and the queue other threads reach it through.
// Derived from DroidDeck's waylandcomp (https://github.com/Droid-Deck/DroidDeck, compositor.c at dc71f4b6b).
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <stdarg.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/file.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <time.h>
#include <unistd.h>

#include "internal.h"

struct comp g_comp;

enum msg_type {
    MSG_STOP, MSG_RESIZE, MSG_REDRAW, MSG_MOTION, MSG_BUTTON, MSG_AXIS, MSG_KEY, MSG_TOUCH, MSG_TYPE_TEXT, MSG_TYPE_KEY,
    MSG_FIELD_COMMIT, MSG_FIELD_COMPOSE, MSG_FIELD_KEY, MSG_ZOOM, MSG_SCROLL
};

/* Written whole by one write(2): smaller than PIPE_BUF. */
struct msg {
    int32_t type, a, b, c;
    double x, y;
    /* Owned by the message: freed once it is handled. */
    char *data;
};

static atomic_int g_queue_fd = -1;

void comp_log(const char *fmt, ...) {
    if (!g_comp.log) return;
    char line[512];
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(line, sizeof(line), fmt, ap);
    va_end(ap);
    g_comp.log(line);
}

uint32_t comp_now_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint32_t)((int64_t)ts.tv_sec * 1000 + ts.tv_nsec / 1000000);
}

static void on_render_idle(void *data) {
    g_comp.render_idle = NULL;
    surfaces_render();
}

void comp_schedule_render(void) {
    if (g_comp.render_idle) return;
    g_comp.render_idle = wl_event_loop_add_idle(wl_display_get_event_loop(g_comp.display),
                                                on_render_idle, NULL);
}

/* ---- wl_output */

int comp_pixels(double units) {
    double pixels = units * g_comp.unit;
    return (int)(pixels < 0 ? pixels - 0.5 : pixels + 0.5);
}

static void output_send_state(struct wl_resource *r) {
    int zoomed = g_comp.unit != g_comp.scale;
    wl_output_send_mode(r, WL_OUTPUT_MODE_CURRENT | WL_OUTPUT_MODE_PREFERRED,
                        zoomed ? g_comp.unit_width : g_comp.width, zoomed ? g_comp.unit_height : g_comp.height,
                        g_comp.refresh_mhz);
    if (wl_resource_get_version(r) >= WL_OUTPUT_SCALE_SINCE_VERSION) wl_output_send_scale(r, g_comp.scale);
    if (wl_resource_get_version(r) >= WL_OUTPUT_DONE_SINCE_VERSION) wl_output_send_done(r);
}

/* A client's wl_output resources, apart from other clients': what one binds costs only it. */
struct output_client {
    struct wl_listener destroy;
    struct wl_list link;
    struct wl_list outputs;
};

static void output_client_gone(struct wl_listener *l, void *data) {
    struct output_client *oc = wl_container_of(l, oc, destroy);
    wl_list_remove(&oc->link);
    free(oc);
}

static struct output_client *output_client_of(struct wl_client *c) {
    struct wl_listener *l = wl_client_get_destroy_late_listener(c, output_client_gone);
    if (!l) return NULL;
    struct output_client *oc = wl_container_of(l, oc, destroy);
    return oc;
}

struct wl_list *comp_client_outputs(struct wl_client *client) {
    struct output_client *oc = output_client_of(client);
    return oc ? &oc->outputs : NULL;
}

static void output_release(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }

static const struct wl_output_interface output_impl = {.release = output_release};

static void output_resource_destroy(struct wl_resource *r) { wl_list_remove(wl_resource_get_link(r)); }

static void bind_output(struct wl_client *c, void *data, uint32_t version, uint32_t id) {
    struct output_client *oc = output_client_of(c);
    if (!oc && (oc = calloc(1, sizeof(*oc)))) {
        oc->destroy.notify = output_client_gone;
        wl_list_init(&oc->outputs);
        wl_list_insert(&g_comp.outputs, &oc->link);
        wl_client_add_destroy_late_listener(c, &oc->destroy);
    }
    struct wl_resource *r = oc ? wl_resource_create(c, &wl_output_interface, (int)version, id) : NULL;
    if (!r) {
        wl_client_post_no_memory(c);
        return;
    }
    wl_resource_set_implementation(r, &output_impl, NULL, output_resource_destroy);
    wl_list_insert(&oc->outputs, wl_resource_get_link(r));
    wl_output_send_geometry(r, 0, 0, 0, 0, WL_OUTPUT_SUBPIXEL_UNKNOWN, "Pagurus", "Android",
                            WL_OUTPUT_TRANSFORM_NORMAL);
    if (version >= WL_OUTPUT_NAME_SINCE_VERSION) wl_output_send_name(r, "PAGURUS-1");
    if (version >= WL_OUTPUT_DESCRIPTION_SINCE_VERSION) wl_output_send_description(r, "Pagurus screen");
    output_send_state(r);
}

/* Rounded up: the last row and column overhang the output rather than leave a gap. */
static int units_of(int pixels, double unit) {
    int units = (int)(pixels / unit);
    return units * unit < pixels - 0.01 ? units + 1 : units;
}

static void resize(int width, int height, int scale) {
    if (width <= 0 || height <= 0 || scale <= 0) return;
    g_comp.app_scale = scale;
    double unit = scale;
    int unit_width = width / scale, unit_height = height / scale;
    if (g_comp.desktop_clients > 0) {
        scale = 1;
        unit = g_comp.desktop_zoom;
        unit_width = units_of(width, unit);
        unit_height = units_of(height, unit);
    }
    if (width == g_comp.width && height == g_comp.height && scale == g_comp.scale && unit == g_comp.unit) return;
    g_comp.width = width;
    g_comp.height = height;
    g_comp.scale = scale;
    g_comp.unit = unit;
    g_comp.unit_width = unit_width;
    g_comp.unit_height = unit_height;
    struct output_client *oc;
    struct wl_resource *r;
    wl_list_for_each(oc, &g_comp.outputs, link) wl_resource_for_each(r, &oc->outputs) output_send_state(r);
    toplevels_configure();
    comp_schedule_render();
}

/* ---- the desktop socket */

struct desktop_client {
    struct wl_listener destroy;
};

static int g_stopping;

static void restore_scale(void *data) { resize(g_comp.width, g_comp.height, g_comp.app_scale); }

/* Runs before the client's resources are gone: the other clients hear of the new scale from an idle callback. */
static void desktop_client_destroyed(struct wl_listener *listener, void *data) {
    struct desktop_client *dc = wl_container_of(listener, dc, destroy);
    wl_list_remove(&dc->destroy.link);
    free(dc);
    if (--g_comp.desktop_clients == 0 && !g_stopping)
        wl_event_loop_add_idle(wl_display_get_event_loop(g_comp.display), restore_scale, NULL);
}

int comp_is_desktop_client(struct wl_client *client) {
    return wl_client_get_destroy_listener(client, desktop_client_destroyed) != NULL;
}

static int on_desktop_connect(int fd, uint32_t mask, void *data) {
    int client_fd = accept4(fd, NULL, NULL, SOCK_CLOEXEC);
    if (client_fd < 0) return 0;
    struct desktop_client *dc = calloc(1, sizeof(*dc));
    struct wl_client *client = dc ? wl_client_create(g_comp.display, client_fd) : NULL;
    if (!client) {
        free(dc);
        close(client_fd);
        return 0;
    }
    dc->destroy.notify = desktop_client_destroyed;
    wl_client_add_destroy_listener(client, &dc->destroy);
    g_comp.desktop_clients++;
    resize(g_comp.width, g_comp.height, g_comp.app_scale);
    return 0;
}

/* ---- the queue */

static int queue_data(enum msg_type type, int32_t a, int32_t b, int32_t c, double x, double y, char *data) {
    int fd = atomic_load(&g_queue_fd);
    struct msg m = {.type = type, .a = a, .b = b, .c = c, .x = x, .y = y, .data = data};
    ssize_t n = -1;
    if (fd >= 0) {
        do n = write(fd, &m, sizeof(m));
        while (n < 0 && errno == EINTR);
    }
    if (n == (ssize_t)sizeof(m)) return 0;
    free(data);
    return -1;
}

static int queue(enum msg_type type, int32_t a, int32_t b, int32_t c, double x, double y) {
    return queue_data(type, a, b, c, x, y, NULL);
}

void comp_stop(void) { queue(MSG_STOP, 0, 0, 0, 0, 0); }
void comp_resize(int width, int height, int scale) { queue(MSG_RESIZE, width, height, scale, 0, 0); }
void comp_redraw(void) { queue(MSG_REDRAW, 0, 0, 0, 0, 0); }
void comp_set_desktop_zoom(double zoom) { queue(MSG_ZOOM, 0, 0, 0, zoom, 0); }

static void set_desktop_zoom(double zoom) {
    if (!(zoom > 0 && zoom <= 8)) return;
    g_comp.desktop_zoom = zoom;
    resize(g_comp.width, g_comp.height, g_comp.app_scale);
}
void comp_pointer_motion(double x, double y) { queue(MSG_MOTION, 0, 0, 0, x, y); }
void comp_pointer_button(uint32_t button, int pressed) { queue(MSG_BUTTON, (int32_t)button, pressed, 0, 0, 0); }
void comp_pointer_axis(int vertical120, int horizontal120) { queue(MSG_AXIS, vertical120, horizontal120, 0, 0, 0); }
void comp_pointer_scroll(double dx, double dy, int stop) { queue(MSG_SCROLL, stop, 0, 0, dx, dy); }
void comp_key(uint32_t key, int pressed) { queue(MSG_KEY, (int32_t)key, pressed, 0, 0, 0); }
void comp_touch(enum comp_touch_action action, int id, double x, double y) { queue(MSG_TOUCH, action, id, 0, x, y); }
uint32_t comp_typing_reader(void) { return input_reader(); }

int comp_type_key(uint32_t reader, uint32_t modifiers, uint32_t key) {
    return queue(MSG_TYPE_KEY, (int32_t)modifiers, (int32_t)key, (int32_t)reader, 0, 0);
}

int comp_type_field_key(uint32_t reader, uint32_t field, uint32_t modifiers, uint32_t key) {
    // A double holds any field number exactly.
    return queue(MSG_FIELD_KEY, (int32_t)modifiers, (int32_t)key, (int32_t)reader, field, 0);
}

int comp_type_text(uint32_t reader, uint32_t modifiers, const char *utf8, size_t length) {
    if (length == 0) return 0;
    if (length > INT32_MAX) return -1;
    char *copy = malloc(length);
    if (!copy) return -1;
    memcpy(copy, utf8, length);
    return queue_data(MSG_TYPE_TEXT, (int32_t)modifiers, (int32_t)length, (int32_t)reader, 0, 0, copy);
}

int comp_type_field_text(uint32_t reader, uint32_t field, int committed, const char *utf8, size_t length) {
    if (committed && length == 0) return 0;
    if (length > INT32_MAX) return -1;
    char *copy = malloc(length ? length : 1);
    if (!copy) return -1;
    memcpy(copy, utf8, length);
    return queue_data(committed ? MSG_FIELD_COMMIT : MSG_FIELD_COMPOSE, (int32_t)field, (int32_t)length,
                      (int32_t)reader, 0, 0, copy);
}

static int on_queue(int fd, uint32_t mask, void *data) {
    struct msg m;
    for (;;) {
        ssize_t n = read(fd, &m, sizeof(m));
        if (n < 0 && errno == EINTR) continue;
        if (n != (ssize_t)sizeof(m)) break;
        switch (m.type) {
        case MSG_STOP: wl_display_terminate(g_comp.display); break;
        case MSG_RESIZE: resize(m.a, m.b, m.c); break;
        case MSG_REDRAW: comp_schedule_render(); break;
        case MSG_ZOOM: set_desktop_zoom(m.x); break;
        case MSG_MOTION: seat_pointer_motion(m.x, m.y); break;
        case MSG_BUTTON: seat_pointer_button((uint32_t)m.a, m.b); break;
        case MSG_AXIS: seat_pointer_axis(m.a, m.b); break;
        case MSG_SCROLL: seat_pointer_scroll(m.x, m.y, m.a); break;
        case MSG_KEY: seat_key((uint32_t)m.a, m.b); break;
        case MSG_TOUCH: seat_touch((enum comp_touch_action)m.a, m.b, m.x, m.y); break;
        case MSG_TYPE_TEXT: input_type_text((uint32_t)m.c, (uint32_t)m.a, m.data, (size_t)m.b); break;
        case MSG_TYPE_KEY: input_type_key((uint32_t)m.c, 0, (uint32_t)m.a, (uint32_t)m.b); break;
        case MSG_FIELD_KEY: input_type_key((uint32_t)m.c, (uint32_t)m.x, (uint32_t)m.a, (uint32_t)m.b); break;
        case MSG_FIELD_COMMIT:
        case MSG_FIELD_COMPOSE:
            input_field_text((uint32_t)m.c, (uint32_t)m.a, m.type == MSG_FIELD_COMMIT, m.data, (size_t)m.b);
            break;
        }
        free(m.data);
    }
    wl_display_flush_clients(g_comp.display);
    return 0;
}

/* Messages written before the queue closed: their data. */
static void discard_queue(int fd) {
    struct msg m;
    ssize_t n;
    while ((n = read(fd, &m, sizeof(m))) == (ssize_t)sizeof(m) || (n < 0 && errno == EINTR))
        if (n > 0) free(m.data);
}

/* ---- start and stop */

/* Held while the compositor runs: libwayland servers (a nested labwc) take the first name whose lock is free, and
 * would replace a socket without one. */
#define LOCKS 3
static int g_lock_fds[LOCKS] = {-1, -1, -1};

static int lock_socket(const char *path) {
    char lock_path[sizeof(((struct sockaddr_un *)0)->sun_path) + 8];
    snprintf(lock_path, sizeof(lock_path), "%s.lock", path);
    int fd = open(lock_path, O_CREAT | O_CLOEXEC | O_RDWR, 0640);
    if (fd < 0 || flock(fd, LOCK_EX | LOCK_NB) != 0) {
        comp_log("%s is in use", path);
        if (fd >= 0) close(fd);
        return -1;
    }
    for (int i = 0; i < LOCKS; i++) {
        if (g_lock_fds[i] < 0) {
            g_lock_fds[i] = fd;
            return 0;
        }
    }
    close(fd);
    return -1;
}

static void unlock_sockets(void) {
    for (int i = 0; i < LOCKS; i++) {
        if (g_lock_fds[i] >= 0) close(g_lock_fds[i]);
        g_lock_fds[i] = -1;
    }
}

static int listen_socket(const char *dir, const char *name) {
    struct sockaddr_un addr = {.sun_family = AF_UNIX};
    if (snprintf(addr.sun_path, sizeof(addr.sun_path), "%s/%s", dir, name) >= (int)sizeof(addr.sun_path)) {
        comp_log("socket path too long: %s/%s", dir, name);
        return -1;
    }
    if (lock_socket(addr.sun_path) != 0) return -1;
    int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (fd < 0) return -1;
    unlink(addr.sun_path);
    if (bind(fd, (struct sockaddr *)&addr, sizeof(addr)) != 0 || listen(fd, 128) != 0) {
        comp_log("cannot listen on %s: %s", addr.sun_path, strerror(errno));
        close(fd);
        return -1;
    }
    return fd;
}

int comp_run(const struct comp_config *config) {
    memset(&g_comp, 0, sizeof(g_comp));
    g_stopping = 0;
    g_comp.renderer = *config->renderer;
    g_comp.log = config->log;
    g_comp.width = config->width > 0 ? config->width : 1280;
    g_comp.height = config->height > 0 ? config->height : 720;
    g_comp.scale = g_comp.app_scale = config->scale > 0 ? config->scale : 1;
    g_comp.unit = g_comp.scale;
    g_comp.unit_width = g_comp.width / g_comp.scale;
    g_comp.unit_height = g_comp.height / g_comp.scale;
    g_comp.desktop_zoom = 1;
    g_comp.refresh_mhz = config->refresh_mhz > 0 ? config->refresh_mhz : 60000;
    g_comp.runtime_dir = strdup(config->runtime_dir);
    wl_list_init(&g_comp.surfaces);
    wl_list_init(&g_comp.toplevels);
    wl_list_init(&g_comp.outputs);

    const char *name = config->socket_name ? config->socket_name : "wayland-0";
    int queue_fds[2] = {-1, -1};
    int listen_fd = -1, desktop_fd = -1, input_fd = -1;
    struct wl_event_source *desktop_source = NULL;
    g_comp.display = wl_display_create();
    if (!g_comp.display) goto fail;
    if (pipe2(queue_fds, O_CLOEXEC | O_NONBLOCK) != 0) goto fail;
    if ((listen_fd = listen_socket(g_comp.runtime_dir, name)) < 0) goto fail;
    if (wl_display_add_socket_fd(g_comp.display, listen_fd) != 0) goto fail;
    listen_fd = -1;

    struct wl_event_loop *loop = wl_display_get_event_loop(g_comp.display);
    struct wl_event_source *queue_source = wl_event_loop_add_fd(loop, queue_fds[0], WL_EVENT_READABLE, on_queue, NULL);
    if (config->desktop_socket_name) {
        if ((desktop_fd = listen_socket(g_comp.runtime_dir, config->desktop_socket_name)) < 0) goto fail;
        desktop_source = wl_event_loop_add_fd(loop, desktop_fd, WL_EVENT_READABLE, on_desktop_connect, NULL);
        if (!desktop_source) goto fail;
    }
    /* Typing is optional: without its socket the screen still starts. */
    if (config->input_socket_name) {
        input_fd = listen_socket(g_comp.runtime_dir, config->input_socket_name);
        if (input_fd < 0 || input_init(loop, input_fd, config->text_field, config->surrounding) != 0) {
            comp_log("typing is not available");
            if (input_fd >= 0) close(input_fd);
        }
        input_fd = -1;
    }
    wl_display_init_shm(g_comp.display);
    wl_global_create(g_comp.display, &wl_output_interface, 4, NULL, bind_output);
    surface_globals_init(g_comp.display);
    clipboard_init(g_comp.display);
    if (seat_init(g_comp.display) != 0) goto fail;

    atomic_store(&g_queue_fd, queue_fds[1]);
    comp_log("listening on %s/%s", g_comp.runtime_dir, name);
    if (config->ready) config->ready();
    wl_display_run(g_comp.display);
    atomic_store(&g_queue_fd, -1);
    g_stopping = 1;
    discard_queue(queue_fds[0]);

    wl_display_destroy_clients(g_comp.display);
    if (queue_source) wl_event_source_remove(queue_source);
    if (desktop_source) wl_event_source_remove(desktop_source);
    if (desktop_fd >= 0) close(desktop_fd);
    input_finish();
    unlock_sockets();
    seat_finish();
    wl_display_destroy(g_comp.display);
    close(queue_fds[0]);
    close(queue_fds[1]);
    free(g_comp.runtime_dir);
    return 0;

fail:
    comp_log("compositor did not start");
    if (listen_fd >= 0) close(listen_fd);
    if (desktop_fd >= 0) close(desktop_fd);
    if (input_fd >= 0) close(input_fd);
    input_finish();
    unlock_sockets();
    if (queue_fds[0] >= 0) close(queue_fds[0]);
    if (queue_fds[1] >= 0) close(queue_fds[1]);
    if (g_comp.display) wl_display_destroy(g_comp.display);
    free(g_comp.runtime_dir);
    return -1;
}
