// SPDX-License-Identifier: GPL-3.0-only
// State shared by the compositor's files. Everything here runs on the compositor thread.
// Derived from DroidDeck's waylandcomp (https://github.com/Droid-Deck/DroidDeck, compositor.c at dc71f4b6b).
#pragma once

#include <stdint.h>
#include <wayland-server.h>

#include "compositor.h"

#define COMP_HIDDEN __attribute__((visibility("hidden")))

enum surface_role { ROLE_NONE, ROLE_TOPLEVEL, ROLE_SUBSURFACE, ROLE_CURSOR };

struct surface_state {
    struct wl_resource *buffer;
    struct wl_listener buffer_destroy;
    int attach;
    int32_t scale;
    int scale_set;
    /* wp_viewport: source in buffer pixels (width < 0: unset), destination in surface units (width < 0: unset). */
    float src[4];
    int src_set;
    int32_t dst[2];
    int dst_set;
    /* xdg_surface window geometry: x, y, width, height in surface units. */
    int32_t geometry[4];
    int geometry_set;
    struct wl_list frames;
    struct wl_list feedback;
};

struct surface {
    struct wl_resource *resource;
    struct wl_list link;
    enum surface_role role;

    struct surface_state pending;

    struct comp_texture *texture;
    int buffer_width, buffer_height;
    int has_content;
    int32_t scale;
    float src[4];
    int32_t dst[2];
    struct wl_list frames;
    struct wl_list feedback;
    struct wl_resource *viewport;

    struct wl_resource *xdg_surface, *xdg_toplevel;
    /* Width 0: unset, the whole surface. */
    int32_t geometry[4];
    int initial_commit, mapped, fullscreen;
    struct wl_list toplevel_link;

    struct surface *parent;
    struct wl_resource *subsurface;
    /* Children in stacking order, bottom first; below_parent ones are drawn under the parent. */
    struct wl_list children;
    struct wl_list child_link;
    int sub_x, sub_y, pending_sub_x, pending_sub_y, sub_pending, below_parent;
};

struct comp {
    struct wl_display *display;
    struct comp_renderer renderer;
    void (*log)(const char *message);
    char *runtime_dir;
    /* scale is what clients get: 1 while desktop_clients > 0, else app_scale. */
    int width, height, scale, app_scale, refresh_mhz;
    /* Output pixels per surface unit: scale, or the desktop's zoom while desktop_clients > 0; the output in surface
     * units. desktop_zoom: as comp_set_desktop_zoom asked. */
    double unit, desktop_zoom;
    int unit_width, unit_height;
    int desktop_clients;
    struct wl_list surfaces;
    /* Mapped and unmapped toplevels, bottom first. */
    struct wl_list toplevels;
    /* Per client that bound wl_output: its outputs. */
    struct wl_list outputs;
    struct wl_event_source *render_idle;
};

COMP_HIDDEN extern struct comp g_comp;

COMP_HIDDEN void comp_log(const char *fmt, ...) __attribute__((format(printf, 1, 2)));
COMP_HIDDEN uint32_t comp_now_ms(void);
COMP_HIDDEN void comp_schedule_render(void);
COMP_HIDDEN int comp_is_desktop_client(struct wl_client *client);
/* Surface units of the output in its pixels, rounded. */
COMP_HIDDEN int comp_pixels(double units);
/* The client's wl_output resources; NULL if it has bound none. */
COMP_HIDDEN struct wl_list *comp_client_outputs(struct wl_client *client);

/* surface.c */
COMP_HIDDEN void surface_globals_init(struct wl_display *display);
COMP_HIDDEN struct surface *surface_from_resource(struct wl_resource *resource);
/* Size in surface units (output pixels / unit). */
COMP_HIDDEN void surface_size(const struct surface *s, int *width, int *height);
/* The topmost surface with content at x, y (surface units of the output), or NULL; *sx, *sy: there in it. */
COMP_HIDDEN struct surface *surface_at(double x, double y, double *sx, double *sy);
/* Where s's top-left corner is, in surface units of the output. */
COMP_HIDDEN void surface_origin(const struct surface *s, double *x, double *y);
/* The toplevel a subsurface belongs to, or s. */
COMP_HIDDEN struct surface *surface_root(struct surface *s);
COMP_HIDDEN struct surface *topmost_toplevel(void);
COMP_HIDDEN void toplevels_configure(void);
COMP_HIDDEN void surfaces_render(void);

/* clipboard.c */
COMP_HIDDEN void clipboard_init(struct wl_display *display);
/* The client with the keyboard focus, or NULL. */
COMP_HIDDEN void clipboard_keyboard_focus(struct wl_client *client);

/* seat.c */
COMP_HIDDEN int seat_init(struct wl_display *display);
COMP_HIDDEN void seat_finish(void);
COMP_HIDDEN void seat_surface_gone(struct surface *s);
COMP_HIDDEN void seat_toplevel_mapped(struct surface *s);
/* Sets *item to the cursor at the pointer, in output pixels; returns 0 when none is shown. */
COMP_HIDDEN int seat_cursor_item(struct comp_draw_item *item);
COMP_HIDDEN void seat_pointer_motion(double x, double y);
COMP_HIDDEN void seat_pointer_button(uint32_t button, int pressed);
COMP_HIDDEN void seat_pointer_axis(int vertical120, int horizontal120);
COMP_HIDDEN void seat_pointer_scroll(double dx, double dy, int stop);
COMP_HIDDEN void seat_key(uint32_t key, int pressed);
COMP_HIDDEN void seat_touch(enum comp_touch_action action, int id, double x, double y);

/* input.c */
/* Takes listen_fd, the input socket. */
COMP_HIDDEN int input_init(struct wl_event_loop *loop, int listen_fd,
                           void (*text_field)(uint32_t reader, int active, uint32_t field, uint32_t hint,
                                              uint32_t purpose),
                           void (*surrounding)(uint32_t reader, uint32_t field, uint32_t cursor, uint32_t anchor,
                                               const char *utf8, size_t length));
COMP_HIDDEN void input_finish(void);
COMP_HIDDEN uint32_t input_reader(void);
COMP_HIDDEN void input_type_text(uint32_t reader, uint32_t modifiers, const char *utf8, size_t length);
COMP_HIDDEN void input_type_key(uint32_t reader, uint32_t field, uint32_t modifiers, uint32_t key);
COMP_HIDDEN void input_field_text(uint32_t reader, uint32_t field, int committed, const char *utf8, size_t length);
