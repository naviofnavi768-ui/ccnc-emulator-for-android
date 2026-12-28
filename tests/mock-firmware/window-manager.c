/*
 * Stand-in for the vendor's compositor module: shows every new application window
 * full screen, on top of the earlier ones. Without a controller, Weston's ivi-shell
 * accepts windows but never displays them.
 */
#include <stdint.h>
#include <libweston/libweston.h>
#include <weston/weston.h>
#include <weston/ivi-layout-export.h>

static const struct ivi_layout_interface *layout;
static struct ivi_layout_layer *layer;
static struct wl_listener created, configured;
static int32_t screen_width, screen_height;

static struct ivi_layout_layer *get_layer(struct weston_compositor *compositor)
{
    if (!layer && !wl_list_empty(&compositor->output_list)) {
        struct weston_output *output = wl_container_of(compositor->output_list.next, output, link);

        screen_width = output->width;
        screen_height = output->height;
        layer = layout->layer_create_with_dimension(1000, screen_width, screen_height);
        layout->layer_set_visibility(layer, true);
        layout->screen_set_render_order(output, &layer, 1);
        layout->commit_changes();
    }
    return layer;
}

static struct weston_compositor *the_compositor;

static void on_created(struct wl_listener *listener, void *data)
{
    struct ivi_layout_surface *surface = data;

    (void)listener;
    if (get_layer(the_compositor)) {
        layout->layer_add_surface(layer, surface);
        layout->surface_set_visibility(surface, true);
        layout->commit_changes();
    }
}

static void on_configured(struct wl_listener *listener, void *data)
{
    struct ivi_layout_surface *surface = data;
    struct weston_surface *weston_surface = layout->surface_get_weston_surface(surface);

    (void)listener;
    if (weston_surface && get_layer(the_compositor)) {
        layout->surface_set_source_rectangle(surface, 0, 0, weston_surface->width, weston_surface->height);
        layout->surface_set_destination_rectangle(surface, 0, 0, screen_width, screen_height);
        layout->commit_changes();
    }
}

WL_EXPORT int wet_module_init(struct weston_compositor *compositor, int *argc, char *argv[])
{
    (void)argc;
    (void)argv;
    the_compositor = compositor;
    layout = ivi_layout_get_api(compositor);
    if (!layout) {
        weston_log("mock window manager: ivi-shell is not loaded\n");
        return -1;
    }
    created.notify = on_created;
    configured.notify = on_configured;
    layout->add_listener_create_surface(&created);
    layout->add_listener_configure_surface(&configured);
    weston_log("mock window manager loaded\n");
    return 0;
}
