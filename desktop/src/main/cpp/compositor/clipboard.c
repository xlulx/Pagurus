// SPDX-License-Identifier: GPL-3.0-only
// wl_data_device_manager: the clipboard between clients. The client with the keyboard focus sees the selection
// and is the only one that may set it or read it; the data goes from the source's client to the receiver's through the pipe the receiver gives. Drag and drop is
// not supported: a drag is cancelled.
// Derived from DroidDeck's waylandcomp (https://github.com/Droid-Deck/DroidDeck, wl_clipboard.c at dc71f4b6b).
#define _GNU_SOURCE
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#include "internal.h"

#define DATA_DEVICE_MANAGER_VERSION 3
#define MAX_MIME_TYPES 64

struct source {
    struct wl_resource *resource;
    char *mime_types[MAX_MIME_TYPES];
    int count;
};

static struct source *g_selection;
/* Offers made for an earlier selection answer nothing. */
static uint32_t g_generation;
static struct wl_list g_devices;
static struct wl_client *g_focus;

/* ---- offers */

static void offer_receive(struct wl_client *c, struct wl_resource *r, const char *mime_type, int32_t fd) {
    uint32_t generation = (uint32_t)(uintptr_t)wl_resource_get_user_data(r);
    if (c == g_focus && g_selection && generation == g_generation) wl_data_source_send_send(g_selection->resource, mime_type, fd);
    close(fd);
}

static void offer_accept(struct wl_client *c, struct wl_resource *r, uint32_t serial, const char *mime_type) {}
static void offer_destroy(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }
static void offer_finish(struct wl_client *c, struct wl_resource *r) {}
static void offer_set_actions(struct wl_client *c, struct wl_resource *r, uint32_t actions, uint32_t preferred) {}

static const struct wl_data_offer_interface offer_impl = {
    .accept = offer_accept, .receive = offer_receive, .destroy = offer_destroy, .finish = offer_finish,
    .set_actions = offer_set_actions};

static void device_send_selection(struct wl_resource *device) {
    if (!g_selection) {
        wl_data_device_send_selection(device, NULL);
        return;
    }
    struct wl_resource *offer =
        wl_resource_create(wl_resource_get_client(device), &wl_data_offer_interface, wl_resource_get_version(device), 0);
    if (!offer) {
        wl_client_post_no_memory(wl_resource_get_client(device));
        return;
    }
    wl_resource_set_implementation(offer, &offer_impl, (void *)(uintptr_t)g_generation, NULL);
    wl_data_device_send_data_offer(device, offer);
    for (int i = 0; i < g_selection->count; i++) wl_data_offer_send_offer(offer, g_selection->mime_types[i]);
    wl_data_device_send_selection(device, offer);
}

static void send_selection_to(struct wl_client *client) {
    struct wl_resource *device;
    wl_resource_for_each(device, &g_devices) if (wl_resource_get_client(device) == client) device_send_selection(device);
}

static void selection_changed(void) {
    g_generation++;
    if (g_focus) send_selection_to(g_focus);
}

void clipboard_keyboard_focus(struct wl_client *client) {
    if (client == g_focus) return;
    g_focus = client;
    if (client) send_selection_to(client);
}

/* ---- sources */

static void source_resource_destroy(struct wl_resource *r) {
    struct source *s = wl_resource_get_user_data(r);
    int was_selection = g_selection == s;
    for (int i = 0; i < s->count; i++) free(s->mime_types[i]);
    free(s);
    if (was_selection) {
        g_selection = NULL;
        selection_changed();
    }
}

static void source_offer(struct wl_client *c, struct wl_resource *r, const char *mime_type) {
    struct source *s = wl_resource_get_user_data(r);
    if (s->count < MAX_MIME_TYPES && (s->mime_types[s->count] = strdup(mime_type))) s->count++;
}

static void source_destroy(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }
static void source_set_actions(struct wl_client *c, struct wl_resource *r, uint32_t actions) {}

static const struct wl_data_source_interface source_impl = {
    .offer = source_offer, .destroy = source_destroy, .set_actions = source_set_actions};

/* ---- devices */

static void device_start_drag(struct wl_client *c, struct wl_resource *r, struct wl_resource *source,
                              struct wl_resource *origin, struct wl_resource *icon, uint32_t serial) {
    if (source && wl_resource_get_user_data(source) != g_selection) wl_data_source_send_cancelled(source);
}

static void device_set_selection(struct wl_client *c, struct wl_resource *r, struct wl_resource *source,
                                 uint32_t serial) {
    struct source *s = source ? wl_resource_get_user_data(source) : NULL;
    if (s == g_selection) return;
    if (c != g_focus) {
        if (s) wl_data_source_send_cancelled(s->resource);
        return;
    }
    if (g_selection) wl_data_source_send_cancelled(g_selection->resource);
    g_selection = s;
    selection_changed();
}

static void device_release(struct wl_client *c, struct wl_resource *r) { wl_resource_destroy(r); }

static const struct wl_data_device_interface device_impl = {
    .start_drag = device_start_drag, .set_selection = device_set_selection, .release = device_release};

static void device_resource_destroy(struct wl_resource *r) { wl_list_remove(wl_resource_get_link(r)); }

/* ---- the manager */

static void manager_create_source(struct wl_client *c, struct wl_resource *r, uint32_t id) {
    struct source *s = calloc(1, sizeof(*s));
    if (s) s->resource = wl_resource_create(c, &wl_data_source_interface, wl_resource_get_version(r), id);
    if (!s || !s->resource) {
        free(s);
        wl_client_post_no_memory(c);
        return;
    }
    wl_resource_set_implementation(s->resource, &source_impl, s, source_resource_destroy);
}

static void manager_get_device(struct wl_client *c, struct wl_resource *r, uint32_t id, struct wl_resource *seat) {
    struct wl_resource *device = wl_resource_create(c, &wl_data_device_interface, wl_resource_get_version(r), id);
    if (!device) {
        wl_client_post_no_memory(c);
        return;
    }
    wl_resource_set_implementation(device, &device_impl, NULL, device_resource_destroy);
    wl_list_insert(&g_devices, wl_resource_get_link(device));
    if (c == g_focus) device_send_selection(device);
}

static const struct wl_data_device_manager_interface manager_impl = {
    .create_data_source = manager_create_source, .get_data_device = manager_get_device};

static void bind_manager(struct wl_client *c, void *data, uint32_t version, uint32_t id) {
    struct wl_resource *r = wl_resource_create(c, &wl_data_device_manager_interface, (int)version, id);
    if (!r) {
        wl_client_post_no_memory(c);
        return;
    }
    wl_resource_set_implementation(r, &manager_impl, NULL, NULL);
}

void clipboard_init(struct wl_display *display) {
    wl_list_init(&g_devices);
    g_selection = NULL;
    g_focus = NULL;
    g_generation = 0;
    wl_global_create(display, &wl_data_device_manager_interface, DATA_DEVICE_MANAGER_VERSION, NULL, bind_manager);
}
