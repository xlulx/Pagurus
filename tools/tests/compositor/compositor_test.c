// SPDX-License-Identifier: GPL-3.0-or-later
// Runs the desktop compositor with a stub renderer in one thread and a Wayland client in another, and checks
// what the client sees and what would be drawn. Usage: compositor_test RUNTIME_DIR
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <pthread.h>
#include <stdarg.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/file.h>
#include <sys/mman.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>
#include <wayland-client.h>

#include "compositor.h"
#include "presentation-time-client-protocol.h"
#include "viewporter-client-protocol.h"
#include "xdg-shell-client-protocol.h"

#define KEYMAP "xkb_keymap { test };"
#define BTN_LEFT 0x110

static int failures;
#define CHECK(cond, ...)                                       \
    do {                                                       \
        if (!(cond)) {                                         \
            fprintf(stderr, "FAIL %s:%d: ", __FILE__, __LINE__); \
            fprintf(stderr, __VA_ARGS__);                      \
            fprintf(stderr, "\n");                             \
            failures++;                                        \
        }                                                      \
    } while (0)

/* ---- stub renderer */

struct comp_texture {
    int width, height;
    uint32_t first_pixel;
};

static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;
static atomic_int g_window = 1;
static int g_draws, g_last_count;
static struct comp_draw_item g_last_items[8];
static struct comp_texture g_last_textures[8];

static int stub_upload(void *data, struct comp_texture **texture, const void *pixels, int width, int height,
                       int stride, uint32_t format) {
    if (!*texture) *texture = calloc(1, sizeof(**texture));
    if (!*texture) return -1;
    (*texture)->width = width;
    (*texture)->height = height;
    memcpy(&(*texture)->first_pixel, pixels, 4);
    return 0;
}

static void stub_destroy(void *data, struct comp_texture *texture) { free(texture); }

static int stub_draw(void *data, const struct comp_draw_item *items, int count) {
    if (!atomic_load(&g_window)) return 0;
    pthread_mutex_lock(&g_lock);
    g_draws++;
    g_last_count = count;
    for (int i = 0; i < count && i < 8; i++) {
        g_last_items[i] = items[i];
        g_last_textures[i] = *items[i].texture;
    }
    pthread_mutex_unlock(&g_lock);
    return 1;
}

static const struct comp_renderer stub_renderer = {
    .upload = stub_upload, .destroy = stub_destroy, .draw = stub_draw,
};

static void log_line(const char *message) { fprintf(stderr, "compositor: %s\n", message); }

static char g_runtime[4096];
static atomic_int g_ready;

static void on_ready(void) { atomic_store(&g_ready, 1); }

static void *run_compositor(void *arg) {
    struct comp_config config = {
        .runtime_dir = g_runtime,
        .socket_name = "wayland-test",
        .desktop_socket_name = "wayland-test-desktop",
        .input_socket_name = "test-input",
        .renderer = &stub_renderer,
        .log = log_line,
        .width = 800,
        .height = 600,
        .scale = 2,
        .refresh_mhz = 60000,
        .ready = on_ready,
    };
    *(int *)arg = comp_run(&config);
    return NULL;
}

/* ---- client state */

static struct wl_display *dpy;
static struct wl_compositor *compositor;
static struct wl_shm *shm;
static struct wl_seat *seat;
static struct wl_output *output;
static struct xdg_wm_base *wm_base;
static struct wp_viewporter *viewporter;
static struct wl_data_device_manager *data_manager;

static struct {
    int width, height, refresh, scale, done;
} out;
static uint32_t seat_caps;
static struct {
    int32_t width, height;
    int activated, maximized;
    uint32_t serial;
    int count;
} configure;
static int frame_done, released;
static struct {
    int format, size, matches, enters, key, key_state;
    uint32_t mods;
} kb;
static struct {
    int enters, buttons, source, stops;
    double x, y, scrolled;
} ptr;
static struct {
    int downs;
    double x, y;
} touch;

static void output_geometry(void *d, struct wl_output *o, int32_t x, int32_t y, int32_t pw, int32_t ph,
                            int32_t subpixel, const char *make, const char *model, int32_t transform) {}
static void output_mode(void *d, struct wl_output *o, uint32_t flags, int32_t w, int32_t h, int32_t refresh) {
    out.width = w;
    out.height = h;
    out.refresh = refresh;
}
static void output_done(void *d, struct wl_output *o) { out.done++; }
static void output_scale(void *d, struct wl_output *o, int32_t factor) { out.scale = factor; }
static void output_name(void *d, struct wl_output *o, const char *name) {}
static void output_description(void *d, struct wl_output *o, const char *description) {}
static const struct wl_output_listener output_listener = {
    output_geometry, output_mode, output_done, output_scale, output_name, output_description,
};

static void seat_capabilities(void *d, struct wl_seat *s, uint32_t caps) { seat_caps = caps; }
static void seat_name(void *d, struct wl_seat *s, const char *name) {}
static const struct wl_seat_listener seat_listener = {seat_capabilities, seat_name};

static void wm_ping(void *d, struct xdg_wm_base *b, uint32_t serial) { xdg_wm_base_pong(b, serial); }
static const struct xdg_wm_base_listener wm_listener = {wm_ping};

static void global(void *d, struct wl_registry *r, uint32_t name, const char *iface, uint32_t version) {
    if (!strcmp(iface, wl_compositor_interface.name)) compositor = wl_registry_bind(r, name, &wl_compositor_interface, 4);
    else if (!strcmp(iface, wl_shm_interface.name)) shm = wl_registry_bind(r, name, &wl_shm_interface, 1);
    else if (!strcmp(iface, wl_seat_interface.name)) {
        seat = wl_registry_bind(r, name, &wl_seat_interface, 8);
        wl_seat_add_listener(seat, &seat_listener, NULL);
    } else if (!strcmp(iface, wl_output_interface.name)) {
        output = wl_registry_bind(r, name, &wl_output_interface, 4);
        wl_output_add_listener(output, &output_listener, NULL);
    } else if (!strcmp(iface, xdg_wm_base_interface.name)) {
        wm_base = wl_registry_bind(r, name, &xdg_wm_base_interface, 3);
        xdg_wm_base_add_listener(wm_base, &wm_listener, NULL);
    } else if (!strcmp(iface, wp_viewporter_interface.name)) {
        viewporter = wl_registry_bind(r, name, &wp_viewporter_interface, 1);
    } else if (!strcmp(iface, wl_data_device_manager_interface.name)) {
        data_manager = wl_registry_bind(r, name, &wl_data_device_manager_interface, 3);
    }
}
static void global_remove(void *d, struct wl_registry *r, uint32_t name) {}
static const struct wl_registry_listener registry_listener = {global, global_remove};

static void xdg_surface_configure(void *d, struct xdg_surface *s, uint32_t serial) {
    configure.serial = serial;
    configure.count++;
    xdg_surface_ack_configure(s, serial);
}
static const struct xdg_surface_listener xdg_surface_listener = {xdg_surface_configure};

static void toplevel_configure(void *d, struct xdg_toplevel *t, int32_t w, int32_t h, struct wl_array *states) {
    configure.width = w;
    configure.height = h;
    configure.activated = configure.maximized = 0;
    uint32_t *state;
    wl_array_for_each(state, states) {
        if (*state == XDG_TOPLEVEL_STATE_ACTIVATED) configure.activated = 1;
        if (*state == XDG_TOPLEVEL_STATE_MAXIMIZED) configure.maximized = 1;
    }
}
static void toplevel_close(void *d, struct xdg_toplevel *t) {}
static const struct xdg_toplevel_listener toplevel_listener = {toplevel_configure, toplevel_close};

static void frame_callback_done(void *d, struct wl_callback *cb, uint32_t time) {
    frame_done++;
    wl_callback_destroy(cb);
}
static const struct wl_callback_listener frame_listener = {frame_callback_done};

static void buffer_release(void *d, struct wl_buffer *b) { released++; }
static const struct wl_buffer_listener buffer_listener = {buffer_release};

static void kb_keymap(void *d, struct wl_keyboard *k, uint32_t format, int32_t fd, uint32_t size) {
    kb.format = (int)format;
    kb.size = (int)size;
    char *map = mmap(NULL, size, PROT_READ, MAP_PRIVATE, fd, 0);
    if (map != MAP_FAILED) {
        kb.matches = size == sizeof(KEYMAP) && memcmp(map, KEYMAP, sizeof(KEYMAP)) == 0;
        munmap(map, size);
    }
    close(fd);
}
static void kb_enter(void *d, struct wl_keyboard *k, uint32_t serial, struct wl_surface *s, struct wl_array *keys) {
    kb.enters++;
}
static void kb_leave(void *d, struct wl_keyboard *k, uint32_t serial, struct wl_surface *s) {}
static void kb_key(void *d, struct wl_keyboard *k, uint32_t serial, uint32_t time, uint32_t key, uint32_t state) {
    kb.key = (int)key;
    kb.key_state = (int)state;
}
static void kb_modifiers(void *d, struct wl_keyboard *k, uint32_t serial, uint32_t depressed, uint32_t latched,
                         uint32_t locked, uint32_t group) {
    kb.mods = depressed;
}
static void kb_repeat(void *d, struct wl_keyboard *k, int32_t rate, int32_t delay) {}
static const struct wl_keyboard_listener kb_listener = {kb_keymap, kb_enter, kb_leave, kb_key, kb_modifiers, kb_repeat};

static void p_enter(void *d, struct wl_pointer *p, uint32_t serial, struct wl_surface *s, wl_fixed_t x, wl_fixed_t y) {
    ptr.enters++;
    ptr.x = wl_fixed_to_double(x);
    ptr.y = wl_fixed_to_double(y);
}
static void p_leave(void *d, struct wl_pointer *p, uint32_t serial, struct wl_surface *s) {}
static void p_motion(void *d, struct wl_pointer *p, uint32_t time, wl_fixed_t x, wl_fixed_t y) {
    ptr.x = wl_fixed_to_double(x);
    ptr.y = wl_fixed_to_double(y);
}
static void p_button(void *d, struct wl_pointer *p, uint32_t serial, uint32_t time, uint32_t button, uint32_t state) {
    if (button == BTN_LEFT && state == WL_POINTER_BUTTON_STATE_PRESSED) ptr.buttons++;
}
static void p_axis(void *d, struct wl_pointer *p, uint32_t time, uint32_t axis, wl_fixed_t value) {
    if (axis == WL_POINTER_AXIS_VERTICAL_SCROLL) ptr.scrolled += wl_fixed_to_double(value);
}
static void p_frame(void *d, struct wl_pointer *p) {}
static void p_axis_source(void *d, struct wl_pointer *p, uint32_t source) { ptr.source = (int)source; }
static void p_axis_stop(void *d, struct wl_pointer *p, uint32_t time, uint32_t axis) { ptr.stops++; }
static void p_axis_discrete(void *d, struct wl_pointer *p, uint32_t axis, int32_t discrete) {}
static void p_axis_value120(void *d, struct wl_pointer *p, uint32_t axis, int32_t value120) {}
static const struct wl_pointer_listener ptr_listener = {
    p_enter, p_leave, p_motion, p_button, p_axis, p_frame, p_axis_source, p_axis_stop, p_axis_discrete,
    p_axis_value120,
};

static void t_down(void *d, struct wl_touch *t, uint32_t serial, uint32_t time, struct wl_surface *s, int32_t id,
                   wl_fixed_t x, wl_fixed_t y) {
    touch.downs++;
    touch.x = wl_fixed_to_double(x);
    touch.y = wl_fixed_to_double(y);
}
static void t_up(void *d, struct wl_touch *t, uint32_t serial, uint32_t time, int32_t id) {}
static void t_motion(void *d, struct wl_touch *t, uint32_t time, int32_t id, wl_fixed_t x, wl_fixed_t y) {}
static void t_frame(void *d, struct wl_touch *t) {}
static void t_cancel(void *d, struct wl_touch *t) {}
static const struct wl_touch_listener touch_listener = {t_down, t_up, t_motion, t_frame, t_cancel};

/* The clipboard: the offer the selection names, and what the source was asked for. */
static struct {
    struct wl_data_offer *offer, *selection;
    int selections, mime_types, sends, cancelled;
} clip;

static void offer_offer(void *d, struct wl_data_offer *o, const char *mime_type) {
    if (!strcmp(mime_type, "text/plain;charset=utf-8")) clip.mime_types++;
}
static void offer_source_actions(void *d, struct wl_data_offer *o, uint32_t actions) {}
static void offer_action(void *d, struct wl_data_offer *o, uint32_t action) {}
static const struct wl_data_offer_listener offer_listener = {offer_offer, offer_source_actions, offer_action};

static void dd_data_offer(void *d, struct wl_data_device *dd, struct wl_data_offer *o) {
    if (clip.offer) wl_data_offer_destroy(clip.offer);
    clip.offer = o;
    clip.mime_types = 0;
    wl_data_offer_add_listener(o, &offer_listener, NULL);
}
static void dd_enter(void *d, struct wl_data_device *dd, uint32_t serial, struct wl_surface *s, wl_fixed_t x,
                     wl_fixed_t y, struct wl_data_offer *o) {}
static void dd_leave(void *d, struct wl_data_device *dd) {}
static void dd_motion(void *d, struct wl_data_device *dd, uint32_t time, wl_fixed_t x, wl_fixed_t y) {}
static void dd_drop(void *d, struct wl_data_device *dd) {}
static void dd_selection(void *d, struct wl_data_device *dd, struct wl_data_offer *o) {
    clip.selection = o;
    clip.selections++;
}
static const struct wl_data_device_listener data_device_listener = {dd_data_offer, dd_enter, dd_leave, dd_motion,
                                                                    dd_drop, dd_selection};

static void source_target(void *d, struct wl_data_source *s, const char *mime_type) {}
static void source_send(void *d, struct wl_data_source *s, const char *mime_type, int32_t fd) {
    if (write(fd, "hello", 5) == 5) clip.sends++;
    close(fd);
}
static void source_cancelled(void *d, struct wl_data_source *s) { clip.cancelled++; }
static void source_dnd_drop_performed(void *d, struct wl_data_source *s) {}
static void source_dnd_finished(void *d, struct wl_data_source *s) {}
static void source_action(void *d, struct wl_data_source *s, uint32_t action) {}
static const struct wl_data_source_listener source_listener = {source_target, source_send, source_cancelled,
                                                               source_dnd_drop_performed, source_dnd_finished,
                                                               source_action};

static struct wl_data_source *make_source(void) {
    struct wl_data_source *source = wl_data_device_manager_create_data_source(data_manager);
    wl_data_source_add_listener(source, &source_listener, NULL);
    wl_data_source_offer(source, "text/plain;charset=utf-8");
    return source;
}

/* Round trips until cond holds or about two seconds pass: input reaches the compositor through its own queue. */
#define WAIT_FOR(cond)                                                 \
    do {                                                               \
        for (int _i = 0; _i < 400 && !(cond); _i++) {                  \
            wl_display_roundtrip(dpy);                                 \
            if (!(cond)) usleep(5000);                                 \
        }                                                              \
    } while (0)

static struct wl_buffer *make_shm_buffer(struct wl_shm *on, int width, int height, uint32_t pixel) {
    int stride = width * 4, size = stride * height;
    FILE *tmp = tmpfile();
    if (!tmp || ftruncate(fileno(tmp), size) != 0) return NULL;
    uint32_t *data = mmap(NULL, (size_t)size, PROT_READ | PROT_WRITE, MAP_SHARED, fileno(tmp), 0);
    if (data == MAP_FAILED) return NULL;
    for (int i = 0; i < width * height; i++) data[i] = pixel;
    munmap(data, (size_t)size);
    struct wl_shm_pool *pool = wl_shm_create_pool(on, fileno(tmp), size);
    struct wl_buffer *buffer = wl_shm_pool_create_buffer(pool, 0, width, height, stride, WL_SHM_FORMAT_ARGB8888);
    wl_shm_pool_destroy(pool);
    fclose(tmp);
    wl_buffer_add_listener(buffer, &buffer_listener, NULL);
    return buffer;
}

static struct wl_buffer *make_buffer(int width, int height, uint32_t pixel) {
    return make_shm_buffer(shm, width, height, pixel);
}

/* A client of the desktop socket, as KWin is. */
static struct {
    struct wl_compositor *compositor;
    struct wl_shm *shm;
    struct wl_seat *seat;
    struct xdg_wm_base *wm_base;
} nested_globals;

static void nested_global(void *d, struct wl_registry *r, uint32_t name, const char *iface, uint32_t version) {
    if (!strcmp(iface, wl_compositor_interface.name))
        nested_globals.compositor = wl_registry_bind(r, name, &wl_compositor_interface, 4);
    else if (!strcmp(iface, wl_shm_interface.name)) nested_globals.shm = wl_registry_bind(r, name, &wl_shm_interface, 1);
    else if (!strcmp(iface, wl_seat_interface.name)) nested_globals.seat = wl_registry_bind(r, name, &wl_seat_interface, 5);
    else if (!strcmp(iface, xdg_wm_base_interface.name))
        nested_globals.wm_base = wl_registry_bind(r, name, &xdg_wm_base_interface, 1);
}
static const struct wl_registry_listener nested_registry_listener = {nested_global, global_remove};

static int connect_input(void) {
    struct sockaddr_un addr = {.sun_family = AF_UNIX};
    if (snprintf(addr.sun_path, sizeof(addr.sun_path), "%.90s/test-input", g_runtime) >= (int)sizeof(addr.sun_path))
        return -1;
    int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (fd >= 0 && connect(fd, (struct sockaddr *)&addr, sizeof(addr)) != 0) {
        close(fd);
        return -1;
    }
    return fd;
}

/* What the input socket's reader got, waiting for want bytes (or until nothing comes); -1 on end of input. */
static ssize_t read_input(int fd, char *buffer, size_t want) {
    size_t got = 0;
    for (int i = 0; i < 400 && got < want; i++) {
        wl_display_roundtrip(dpy);
        ssize_t n = recv(fd, buffer + got, want - got, MSG_DONTWAIT);
        if (n == 0) return got ? (ssize_t)got : -1;
        if (n > 0) got += (size_t)n;
        else usleep(5000);
    }
    return (ssize_t)got;
}

/* Another client of the compositor's socket, with two outputs bound. */
struct other {
    struct wl_display *dpy;
    struct wl_compositor *compositor;
    struct wl_subcompositor *subcompositor;
    struct wl_shm *shm;
    struct xdg_wm_base *wm_base;
    struct wl_seat *seat;
    struct wl_data_device_manager *data_manager;
    struct wp_presentation *presentation;
    int sync_outputs, presented;
};

static void other_global(void *d, struct wl_registry *r, uint32_t name, const char *iface, uint32_t version) {
    struct other *o = d;
    if (!strcmp(iface, wl_compositor_interface.name)) o->compositor = wl_registry_bind(r, name, &wl_compositor_interface, 4);
    else if (!strcmp(iface, wl_subcompositor_interface.name))
        o->subcompositor = wl_registry_bind(r, name, &wl_subcompositor_interface, 1);
    else if (!strcmp(iface, wl_shm_interface.name)) o->shm = wl_registry_bind(r, name, &wl_shm_interface, 1);
    else if (!strcmp(iface, xdg_wm_base_interface.name))
        o->wm_base = wl_registry_bind(r, name, &xdg_wm_base_interface, 3);
    else if (!strcmp(iface, wl_seat_interface.name)) o->seat = wl_registry_bind(r, name, &wl_seat_interface, 5);
    else if (!strcmp(iface, wl_data_device_manager_interface.name))
        o->data_manager = wl_registry_bind(r, name, &wl_data_device_manager_interface, 3);
    else if (!strcmp(iface, wp_presentation_interface.name))
        o->presentation = wl_registry_bind(r, name, &wp_presentation_interface, 1);
    else if (!strcmp(iface, wl_output_interface.name)) {
        wl_registry_bind(r, name, &wl_output_interface, 1);
        wl_registry_bind(r, name, &wl_output_interface, 1);
    }
}
static const struct wl_registry_listener other_registry_listener = {other_global, global_remove};

static void other_connect(struct other *o) {
    char path[4200];
    snprintf(path, sizeof(path), "%s/wayland-test", g_runtime);
    memset(o, 0, sizeof(*o));
    o->dpy = wl_display_connect(path);
    if (!o->dpy) return;
    wl_registry_add_listener(wl_display_get_registry(o->dpy), &other_registry_listener, o);
    wl_display_roundtrip(o->dpy);
}

/* The protocol error the compositor sent the other client, and on which interface; -1 without one. */
static int other_error(struct other *o, const struct wl_interface **iface) {
    for (int i = 0; i < 3; i++) wl_display_roundtrip(o->dpy);
    uint32_t id;
    *iface = NULL;
    if (wl_display_get_error(o->dpy) != EPROTO) return -1;
    return (int)wl_display_get_protocol_error(o->dpy, iface, &id);
}

static void fb_sync_output(void *d, struct wp_presentation_feedback *f, struct wl_output *output) {
    ((struct other *)d)->sync_outputs++;
}
static void fb_presented(void *d, struct wp_presentation_feedback *f, uint32_t sec_hi, uint32_t sec_lo,
                         uint32_t nsec, uint32_t refresh, uint32_t seq_hi, uint32_t seq_lo, uint32_t flags) {
    ((struct other *)d)->presented++;
    wp_presentation_feedback_destroy(f);
}
static void fb_discarded(void *d, struct wp_presentation_feedback *f) { wp_presentation_feedback_destroy(f); }
static const struct wp_presentation_feedback_listener feedback_listener = {fb_sync_output, fb_presented,
                                                                           fb_discarded};

/* A client that breaks the protocol is told so and dropped; the compositor goes on. */
static void check_misuse(const char *what, const struct wl_interface *want_iface, int want_code,
                         void (*misuse)(struct other *o)) {
    struct other o;
    other_connect(&o);
    CHECK(o.dpy && o.compositor && o.subcompositor && o.wm_base, "%s: no client", what);
    if (!o.dpy) return;
    misuse(&o);
    const struct wl_interface *iface;
    int code = other_error(&o, &iface);
    CHECK(code == want_code && iface == want_iface, "%s: error %d on %s", what, code, iface ? iface->name : "none");
    wl_display_disconnect(o.dpy);
    CHECK(wl_display_roundtrip(dpy) >= 0, "%s: the compositor went", what);
}

static void two_subsurfaces(struct other *o) {
    struct wl_surface *parent = wl_compositor_create_surface(o->compositor);
    struct wl_surface *child = wl_compositor_create_surface(o->compositor);
    wl_subcompositor_get_subsurface(o->subcompositor, child, parent);
    wl_subcompositor_get_subsurface(o->subcompositor, child, parent);
}

static void subsurface_above_itself(struct other *o) {
    struct wl_surface *parent = wl_compositor_create_surface(o->compositor);
    struct wl_surface *child = wl_compositor_create_surface(o->compositor);
    wl_subsurface_place_above(wl_subcompositor_get_subsurface(o->subcompositor, child, parent), child);
}

static void subsurface_above_a_stranger(struct other *o) {
    struct wl_surface *parent = wl_compositor_create_surface(o->compositor);
    struct wl_surface *child = wl_compositor_create_surface(o->compositor);
    struct wl_surface *stranger = wl_compositor_create_surface(o->compositor);
    wl_subsurface_place_below(wl_subcompositor_get_subsurface(o->subcompositor, child, parent), stranger);
}

static void two_toplevels(struct other *o) {
    struct xdg_surface *xs = xdg_wm_base_get_xdg_surface(o->wm_base, wl_compositor_create_surface(o->compositor));
    xdg_surface_get_toplevel(xs);
    xdg_surface_get_toplevel(xs);
}

static void xdg_surface_before_its_toplevel(struct other *o) {
    struct wl_surface *surface = wl_compositor_create_surface(o->compositor);
    struct xdg_surface *xs = xdg_wm_base_get_xdg_surface(o->wm_base, surface);
    xdg_surface_get_toplevel(xs);
    wl_surface_commit(surface);
    wl_display_roundtrip(o->dpy);
    xdg_surface_destroy(xs);
    wl_surface_commit(surface);
}

static int draws(void) {
    pthread_mutex_lock(&g_lock);
    int n = g_draws;
    pthread_mutex_unlock(&g_lock);
    return n;
}

int main(int argc, char **argv) {
    if (argc != 2) return 2;
    snprintf(g_runtime, sizeof(g_runtime), "%s", argv[1]);
    char path[4200];
    snprintf(path, sizeof(path), "%s/keymap.xkb", g_runtime);
    FILE *f = fopen(path, "w");
    if (!f) return 2;
    fputs(KEYMAP, f);
    fclose(f);

    int result = -2;
    pthread_t thread;
    pthread_create(&thread, NULL, run_compositor, &result);
    snprintf(path, sizeof(path), "%s/wayland-test", g_runtime);
    for (int i = 0; i < 400 && !atomic_load(&g_ready); i++) usleep(5000);
    if (atomic_load(&g_ready)) dpy = wl_display_connect(path);
    if (!dpy) {
        fprintf(stderr, "FAIL: cannot connect to %s\n", path);
        return 1;
    }
    /* Its sockets are locked as libwayland's are, so other servers (a nested labwc) take another name. */
    snprintf(path, sizeof(path), "%s/wayland-test.lock", g_runtime);
    int lock_fd = open(path, O_RDWR | O_CLOEXEC);
    CHECK(lock_fd >= 0 && flock(lock_fd, LOCK_EX | LOCK_NB) != 0, "%s is not locked", path);
    if (lock_fd >= 0) close(lock_fd);

    struct wl_registry *registry = wl_display_get_registry(dpy);
    wl_registry_add_listener(registry, &registry_listener, NULL);
    wl_display_roundtrip(dpy);
    wl_display_roundtrip(dpy);
    CHECK(compositor && shm && seat && output && wm_base && viewporter && data_manager, "missing globals");
    CHECK(out.width == 800 && out.height == 600 && out.scale == 2 && out.refresh == 60000 && out.done,
          "output %dx%d scale %d refresh %d", out.width, out.height, out.scale, out.refresh);
    CHECK(seat_caps == (WL_SEAT_CAPABILITY_POINTER | WL_SEAT_CAPABILITY_KEYBOARD | WL_SEAT_CAPABILITY_TOUCH),
          "seat capabilities %u", seat_caps);

    struct wl_keyboard *keyboard = wl_seat_get_keyboard(seat);
    wl_keyboard_add_listener(keyboard, &kb_listener, NULL);
    struct wl_pointer *pointer = wl_seat_get_pointer(seat);
    wl_pointer_add_listener(pointer, &ptr_listener, NULL);
    struct wl_touch *touch_res = wl_seat_get_touch(seat);
    wl_touch_add_listener(touch_res, &touch_listener, NULL);
    wl_display_roundtrip(dpy);
    CHECK(kb.format == WL_KEYBOARD_KEYMAP_FORMAT_XKB_V1 && kb.matches, "keymap format %d size %d", kb.format,
          kb.size);

    /* A window: configured to the output in surface units, then mapped by its first buffer. */
    struct wl_surface *surface = wl_compositor_create_surface(compositor);
    struct xdg_surface *xs = xdg_wm_base_get_xdg_surface(wm_base, surface);
    xdg_surface_add_listener(xs, &xdg_surface_listener, NULL);
    struct xdg_toplevel *toplevel = xdg_surface_get_toplevel(xs);
    xdg_toplevel_add_listener(toplevel, &toplevel_listener, NULL);
    wl_surface_commit(surface);
    WAIT_FOR(configure.count > 0);
    CHECK(configure.width == 400 && configure.height == 300 && configure.activated && configure.maximized,
          "configure %dx%d activated %d maximized %d", configure.width, configure.height, configure.activated,
          configure.maximized);

    struct wl_buffer *buffer = make_buffer(800, 600, 0xff112233);
    wl_surface_set_buffer_scale(surface, 2);
    wl_surface_attach(surface, buffer, 0, 0);
    wl_callback_add_listener(wl_surface_frame(surface), &frame_listener, NULL);
    wl_surface_commit(surface);
    WAIT_FOR(frame_done == 1 && released == 1);
    CHECK(frame_done == 1 && released == 1, "frame %d released %d", frame_done, released);
    pthread_mutex_lock(&g_lock);
    CHECK(g_last_count == 1 && g_last_items[0].x == 0 && g_last_items[0].width == 800 &&
              g_last_items[0].height == 600 && g_last_items[0].src_width == 800 && g_last_textures[0].width == 800 &&
              g_last_textures[0].first_pixel == 0xff112233,
          "drawn %d items, first %dx%d from %gx%g, pixel %08x", g_last_count, g_last_items[0].width,
          g_last_items[0].height, g_last_items[0].src_width, g_last_items[0].src_height,
          g_last_textures[0].first_pixel);
    pthread_mutex_unlock(&g_lock);
    WAIT_FOR(kb.enters == 1);
    CHECK(kb.enters == 1, "keyboard enters %d", kb.enters);

    /* Keys: Shift is a modifier, A a key. */
    comp_key(42, 1);
    comp_key(30, 1);
    WAIT_FOR(kb.key == 30 && kb.key_state == WL_KEYBOARD_KEY_STATE_PRESSED);
    CHECK(kb.key == 30 && kb.key_state == WL_KEYBOARD_KEY_STATE_PRESSED && kb.mods == 0x1, "key %d state %d mods %u",
          kb.key, kb.key_state, kb.mods);
    comp_key(30, 0);
    comp_key(42, 0);
    WAIT_FOR(kb.mods == 0);
    CHECK(kb.mods == 0, "mods after release %u", kb.mods);

    /* Pointer and touch: output pixels become surface units (scale 2). */
    comp_pointer_motion(200, 100);
    WAIT_FOR(ptr.enters == 1);
    CHECK(ptr.enters == 1 && ptr.x == 100 && ptr.y == 50, "pointer enters %d at %g,%g", ptr.enters, ptr.x, ptr.y);
    comp_pointer_button(BTN_LEFT, 1);
    comp_pointer_button(BTN_LEFT, 0);
    WAIT_FOR(ptr.buttons == 1);
    CHECK(ptr.buttons == 1, "button presses %d", ptr.buttons);
    comp_pointer_scroll(0, 30, 0);
    comp_pointer_scroll(0, 0, 1);
    WAIT_FOR(ptr.stops == 2);
    CHECK(ptr.source == WL_POINTER_AXIS_SOURCE_FINGER && ptr.scrolled == 2.5 && ptr.stops == 2,
          "finger scroll source %d by %g, stops %d", ptr.source, ptr.scrolled, ptr.stops);
    comp_touch(COMP_TOUCH_DOWN, 3, 20, 40);
    WAIT_FOR(touch.downs == 1);
    CHECK(touch.downs == 1 && touch.x == 10 && touch.y == 20, "touch downs %d at %g,%g", touch.downs, touch.x,
          touch.y);
    comp_touch(COMP_TOUCH_UP, 3, 20, 40);

    /* The clipboard: the focused client sees its own selection and reads it through a pipe. */
    struct wl_data_device *data_device = wl_data_device_manager_get_data_device(data_manager, seat);
    wl_data_device_add_listener(data_device, &data_device_listener, NULL);
    WAIT_FOR(clip.selections == 1);
    CHECK(clip.selections == 1 && !clip.selection, "first selection %d %p", clip.selections, (void *)clip.selection);
    struct wl_data_source *source = make_source();
    wl_data_device_set_selection(data_device, source, 0);
    WAIT_FOR(clip.selections == 2);
    CHECK(clip.selection && clip.selection == clip.offer && clip.mime_types == 1, "selection %p, %d mime types",
          (void *)clip.selection, clip.mime_types);
    int fds[2];
    CHECK(pipe(fds) == 0, "pipe");
    wl_data_offer_receive(clip.selection, "text/plain;charset=utf-8", fds[1]);
    close(fds[1]);
    WAIT_FOR(clip.sends == 1);
    char text[16] = {0};
    CHECK(clip.sends == 1 && read(fds[0], text, sizeof(text) - 1) == 5 && !strcmp(text, "hello"), "pasted '%s'",
          text);
    close(fds[0]);
    struct wl_data_source *second = make_source();
    wl_data_device_set_selection(data_device, second, 0);
    WAIT_FOR(clip.cancelled == 1 && clip.selections == 3);
    CHECK(clip.cancelled == 1 && clip.selections == 3, "replaced selection: cancelled %d, selections %d",
          clip.cancelled, clip.selections);
    wl_data_source_destroy(second);
    WAIT_FOR(clip.selections == 4);
    CHECK(clip.selections == 4 && !clip.selection, "selection after its source went: %p", (void *)clip.selection);
    wl_data_source_destroy(source);

    /* Only the client with the keyboard focus sets the selection: another's source is cancelled. */
    struct other unfocused;
    other_connect(&unfocused);
    CHECK(unfocused.dpy && unfocused.data_manager && unfocused.seat, "clipboard: no other client");
    if (unfocused.dpy) {
        int cancelled = clip.cancelled;
        struct wl_data_source *theirs = wl_data_device_manager_create_data_source(unfocused.data_manager);
        wl_data_source_add_listener(theirs, &source_listener, NULL);
        wl_data_source_offer(theirs, "text/plain;charset=utf-8");
        wl_data_device_set_selection(wl_data_device_manager_get_data_device(unfocused.data_manager, unfocused.seat),
                                     theirs, 0);
        for (int i = 0; i < 3; i++) wl_display_roundtrip(unfocused.dpy);
        for (int i = 0; i < 3; i++) wl_display_roundtrip(dpy);
        CHECK(clip.cancelled == cancelled + 1 && clip.selections == 4,
              "unfocused selection: cancelled %d, selections %d", clip.cancelled - cancelled, clip.selections);
        wl_display_disconnect(unfocused.dpy);
    }
    if (clip.offer) wl_data_offer_destroy(clip.offer);
    wl_data_device_release(data_device);

    /* Presentation feedback names the outputs its client bound, each one. */
    struct other presenting;
    other_connect(&presenting);
    CHECK(presenting.dpy && presenting.presentation && presenting.shm, "presentation: no other client");
    if (presenting.dpy && presenting.presentation) {
        struct wl_surface *shown = wl_compositor_create_surface(presenting.compositor);
        wl_surface_attach(shown, make_shm_buffer(presenting.shm, 4, 4, 0xffffffff), 0, 0);
        wp_presentation_feedback_add_listener(wp_presentation_feedback(presenting.presentation, shown),
                                              &feedback_listener, &presenting);
        wl_surface_commit(shown);
        for (int i = 0; i < 400 && !presenting.presented; i++) {
            wl_display_roundtrip(presenting.dpy);
            if (!presenting.presented) usleep(5000);
        }
        CHECK(presenting.presented == 1 && presenting.sync_outputs == 2, "presented %d, on %d outputs",
              presenting.presented, presenting.sync_outputs);
        wl_display_disconnect(presenting.dpy);
    }

    check_misuse("two sub-surfaces", &wl_subcompositor_interface, WL_SUBCOMPOSITOR_ERROR_BAD_SURFACE,
                 two_subsurfaces);
    check_misuse("a sub-surface above itself", &wl_subsurface_interface, WL_SUBSURFACE_ERROR_BAD_SURFACE,
                 subsurface_above_itself);
    check_misuse("a sub-surface below a stranger", &wl_subsurface_interface, WL_SUBSURFACE_ERROR_BAD_SURFACE,
                 subsurface_above_a_stranger);
    check_misuse("two toplevels", &xdg_surface_interface, XDG_SURFACE_ERROR_ALREADY_CONSTRUCTED, two_toplevels);
    /* The client let its xdg_surface go already: libwayland cannot tell it which interface the error is on. */
    check_misuse("an xdg_surface gone before its toplevel", NULL, XDG_SURFACE_ERROR_DEFUNCT_ROLE_OBJECT,
                 xdg_surface_before_its_toplevel);

    /* Window geometry: its corner goes to the output's, and input follows (client-side decorations above it). */
    int drawn = draws();
    xdg_surface_set_window_geometry(xs, 10, 20, 380, 280);
    wl_surface_commit(surface);
    WAIT_FOR(draws() > drawn);
    pthread_mutex_lock(&g_lock);
    CHECK(g_last_items[0].x == -20 && g_last_items[0].y == -40, "geometry: drawn at %d,%d", g_last_items[0].x,
          g_last_items[0].y);
    pthread_mutex_unlock(&g_lock);
    comp_pointer_motion(200, 100);
    WAIT_FOR(ptr.x == 110 && ptr.y == 70);
    CHECK(ptr.x == 110 && ptr.y == 70, "geometry: pointer at %g,%g", ptr.x, ptr.y);
    xdg_surface_set_window_geometry(xs, 0, 0, 400, 300);
    wl_surface_commit(surface);

    /* A viewport sets the size in surface units. */
    struct wp_viewport *viewport = wp_viewporter_get_viewport(viewporter, surface);
    wp_viewport_set_destination(viewport, 200, 100);
    wl_callback_add_listener(wl_surface_frame(surface), &frame_listener, NULL);
    wl_surface_commit(surface);
    WAIT_FOR(frame_done == 2);
    pthread_mutex_lock(&g_lock);
    CHECK(frame_done == 2 && g_last_items[0].width == 400 && g_last_items[0].height == 200,
          "viewport: frame %d, drawn %dx%d", frame_done, g_last_items[0].width, g_last_items[0].height);
    pthread_mutex_unlock(&g_lock);

    /* Without a window, frame callbacks wait for one. */
    atomic_store(&g_window, 0);
    wl_callback_add_listener(wl_surface_frame(surface), &frame_listener, NULL);
    wl_surface_commit(surface);
    for (int i = 0; i < 10; i++) wl_display_roundtrip(dpy);
    CHECK(frame_done == 2, "frame done without a window");
    atomic_store(&g_window, 1);
    comp_redraw();
    WAIT_FOR(frame_done == 3);
    CHECK(frame_done == 3, "frame after the window came back: %d", frame_done);

    /* A toplevel that changes its buffer scale is sent its size again (KWin sizes its buffer then); not when the
     * scale stays. */
    int rescale_configures = configure.count;
    wl_surface_set_buffer_scale(surface, 3);
    wl_surface_commit(surface);
    WAIT_FOR(configure.count > rescale_configures);
    CHECK(configure.count == rescale_configures + 1, "new buffer scale: %d configures",
          configure.count - rescale_configures);
    wl_surface_set_buffer_scale(surface, 3);
    wl_surface_commit(surface);
    for (int i = 0; i < 5; i++) wl_display_roundtrip(dpy);
    CHECK(configure.count == rescale_configures + 1, "same buffer scale: %d configures",
          configure.count - rescale_configures);
    wl_surface_set_buffer_scale(surface, 2);
    wl_surface_commit(surface);
    WAIT_FOR(configure.count > rescale_configures + 1);

    /* A client of the desktop socket gets pixels: scale 1 while it is connected, then the app's scale again. */
    snprintf(path, sizeof(path), "%s/wayland-test-desktop", g_runtime);
    struct wl_display *nested = wl_display_connect(path);
    CHECK(nested != NULL, "cannot connect to %s", path);
    if (nested) {
        WAIT_FOR(out.scale == 1 && configure.width == 800);
        CHECK(out.scale == 1 && configure.width == 800 && configure.height == 600,
              "desktop client: scale %d, configure %dx%d", out.scale, configure.width, configure.height);
        /* KWin's cursor comes in the pixels of its window's scale, hotspot too, at buffer scale 1: shown at that
         * scale. */
        wl_registry_add_listener(wl_display_get_registry(nested), &nested_registry_listener, NULL);
        wl_display_roundtrip(nested);
        struct wl_surface *kwin = wl_compositor_create_surface(nested_globals.compositor);
        struct xdg_surface *kwin_xs = xdg_wm_base_get_xdg_surface(nested_globals.wm_base, kwin);
        struct xdg_toplevel *kwin_toplevel = xdg_surface_get_toplevel(kwin_xs);
        wl_surface_commit(kwin);
        wl_display_roundtrip(nested);
        wl_surface_set_buffer_scale(kwin, 2);
        wl_surface_attach(kwin, make_shm_buffer(nested_globals.shm, 1600, 1200, 0xff445566), 0, 0);
        wl_surface_commit(kwin);
        struct wl_pointer *kwin_pointer = wl_seat_get_pointer(nested_globals.seat);
        wl_display_roundtrip(nested);
        comp_pointer_motion(300, 200);
        for (int i = 0; i < 5; i++) {
            wl_display_roundtrip(nested);
            usleep(5000);
        }
        struct wl_surface *kwin_cursor = wl_compositor_create_surface(nested_globals.compositor);
        wl_surface_attach(kwin_cursor, make_shm_buffer(nested_globals.shm, 64, 64, 0xffffffff), 0, 0);
        wl_surface_commit(kwin_cursor);
        wl_pointer_set_cursor(kwin_pointer, 0, kwin_cursor, 8, 8);
        wl_display_roundtrip(nested);
        WAIT_FOR(g_last_count > 1 && g_last_items[g_last_count - 1].width == 32);
        pthread_mutex_lock(&g_lock);
        struct comp_draw_item drawn_cursor = g_last_items[g_last_count - 1];
        pthread_mutex_unlock(&g_lock);
        CHECK(drawn_cursor.width == 32 && drawn_cursor.height == 32 && drawn_cursor.x == 296 && drawn_cursor.y == 196,
              "KWin's cursor drawn %dx%d at %d,%d", drawn_cursor.width, drawn_cursor.height, drawn_cursor.x,
              drawn_cursor.y);
        wl_pointer_release(kwin_pointer);
        wl_surface_destroy(kwin_cursor);
        xdg_toplevel_destroy(kwin_toplevel);
        xdg_surface_destroy(kwin_xs);
        wl_surface_destroy(kwin);
        wl_display_roundtrip(nested);
        /* Or the desktop's zoom: fewer pixels, drawn larger, and input in them. */
        int zoom_drawn = draws();
        comp_set_desktop_zoom(1.25);
        WAIT_FOR(configure.width == 640 && draws() > zoom_drawn);
        pthread_mutex_lock(&g_lock);
        CHECK(out.width == 640 && out.height == 480 && out.scale == 1 && configure.width == 640 &&
                  configure.height == 480 && g_last_items[0].width == 250 && g_last_items[0].height == 125,
              "zoom: output %dx%d scale %d, configure %dx%d, drawn %dx%d", out.width, out.height, out.scale,
              configure.width, configure.height, g_last_items[0].width, g_last_items[0].height);
        pthread_mutex_unlock(&g_lock);
        comp_pointer_motion(100, 50);
        WAIT_FOR(ptr.x == 80 && ptr.y == 40);
        CHECK(ptr.x == 80 && ptr.y == 40, "zoom: pointer at %g,%g", ptr.x, ptr.y);
        /* Turned to portrait, the zoom stays. */
        comp_set_desktop_zoom(1.5);
        comp_resize(1080, 2400, 2);
        WAIT_FOR(configure.width == 720);
        CHECK(out.width == 720 && out.height == 1600 && configure.width == 720 && configure.height == 1600,
              "portrait zoom: output %dx%d, configure %dx%d", out.width, out.height, configure.width,
              configure.height);
        comp_set_desktop_zoom(1);
        comp_resize(800, 600, 2);
        WAIT_FOR(configure.width == 800);
        wl_display_disconnect(nested);
        WAIT_FOR(out.scale == 2 && configure.width == 400);
        CHECK(out.scale == 2 && configure.width == 400 && configure.height == 300,
              "desktop client gone: scale %d, configure %dx%d", out.scale, configure.width, configure.height);
    }

    /* Typing goes to the input socket's reader, the latest one connected, in order; what was typed for another
     * reader is dropped. */
    CHECK(comp_typing_reader() == 0, "input: a reader before one connected");
    comp_type_text(0, 0, "lost", 4);
    int old_reader = connect_input();
    CHECK(old_reader >= 0, "cannot connect to the input socket");
    char typed[64];
    static const char want[] = "T\x0a\0\0\0\x04\0\0\0\xc4\x9f\xf0\x9f\x98\x80"
                               "K\x08\0\0\0\x01\0\0\0\x1c\0\0\0";
    for (int i = 0; i < 100; i++) {
        wl_display_roundtrip(dpy);
        usleep(2000);
    }
    uint32_t old_id = comp_typing_reader();
    CHECK(old_id != 0, "input: no reader once one connected");
    comp_type_text(old_id, 4, "\xc4\x9f\xf0\x9f\x98\x80", 6);
    comp_type_key(old_id, 1, 28);
    ssize_t n = read_input(old_reader, typed, sizeof(want) - 1);
    CHECK(n == (ssize_t)sizeof(want) - 1 && memcmp(typed, want, sizeof(want) - 1) == 0, "input: read %zd bytes", n);
    int new_reader = connect_input();
    for (int i = 0; i < 100; i++) {
        wl_display_roundtrip(dpy);
        usleep(2000);
    }
    CHECK(read_input(old_reader, typed, 1) == -1, "input: the first reader was not closed");
    uint32_t new_id = comp_typing_reader();
    CHECK(new_id != 0 && new_id != old_id, "input: reader %u after %u", new_id, old_id);
    comp_type_key(old_id, 0, 111);
    comp_type_key(new_id, 0, 14);
    n = read_input(new_reader, typed, 13);
    CHECK(n == 13 && typed[0] == 'K' && typed[9] == 14, "input: second reader read %zd bytes", n);
    close(old_reader);
    close(new_reader);

    /* A resize reaches outputs and toplevels. */
    int configures = configure.count, before = draws();
    comp_resize(1000, 800, 1);
    WAIT_FOR(configure.count > configures && out.width == 1000);
    CHECK(out.width == 1000 && out.height == 800 && out.scale == 1 && configure.width == 1000 &&
              configure.height == 800,
          "resize: output %dx%d scale %d, configure %dx%d", out.width, out.height, out.scale, configure.width,
          configure.height);
    WAIT_FOR(draws() > before);
    CHECK(draws() > before, "no draw after resize");

    wl_keyboard_release(keyboard);
    wl_pointer_release(pointer);
    wl_touch_release(touch_res);
    wp_viewport_destroy(viewport);
    xdg_toplevel_destroy(toplevel);
    xdg_surface_destroy(xs);
    wl_surface_destroy(surface);
    wl_buffer_destroy(buffer);
    wl_display_roundtrip(dpy);
    wl_data_device_manager_destroy(data_manager);
    wl_registry_destroy(registry);
    wl_display_disconnect(dpy);

    CHECK(comp_type_key(0, 0, 30) == 0, "typing was not queued");
    comp_stop();
    pthread_join(thread, NULL);
    CHECK(result == 0, "comp_run returned %d", result);
    /* What cannot be queued is reported lost, so the app does not correct it. */
    CHECK(comp_type_key(0, 0, 30) != 0, "typing after the compositor stopped was not reported lost");
    CHECK(comp_type_text(0, 0, "a", 1) != 0, "text after the compositor stopped was not reported lost");
    if (failures) return 1;
    printf("compositor ok\n");
    return 0;
}
