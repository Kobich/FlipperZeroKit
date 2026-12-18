#pragma once

#include <gui/gui.h>
#include <notification/notification_messages.h>
#include <string.h>
#include <storage/storage.h>

typedef struct {
    NotificationApp* notification;
    Gui* gui;
    ViewPort* port;
    const char* title;
    const char* status;
} ScanDisplay;

static void scan_draw(Canvas* canvas, void* context) {
    ScanDisplay* display = context;
    canvas_clear(canvas);
    canvas_set_font(canvas, FontPrimary);
    canvas_draw_str_aligned(canvas, 64, 18, AlignCenter, AlignCenter, display->title);
    canvas_set_font(canvas, FontSecondary);
    canvas_draw_str_aligned(canvas, 64, 42, AlignCenter, AlignCenter, display->status);
}

static void scan_display_open(ScanDisplay* display, const char* title) {
    display->notification = furi_record_open(RECORD_NOTIFICATION);
    notification_message(display->notification, &sequence_display_backlight_enforce_on);
    display->gui = furi_record_open(RECORD_GUI);
    display->port = view_port_alloc();
    display->title = title;
    display->status = "Scanning... Hold tag close";
    view_port_draw_callback_set(display->port, scan_draw, display);
    gui_add_view_port(display->gui, display->port, GuiLayerFullscreen);
}

static void scan_display_close(ScanDisplay* display, const char* status) {
    gui_remove_view_port(display->gui, display->port);
    display->status = status;
    gui_add_view_port(display->gui, display->port, GuiLayerFullscreen);
    furi_delay_ms(1800);
    gui_remove_view_port(display->gui, display->port);
    view_port_free(display->port);
    furi_record_close(RECORD_GUI);
    notification_message(display->notification, &sequence_display_backlight_enforce_auto);
    furi_record_close(RECORD_NOTIFICATION);
}

// Bare IDs retain the explicit report-import API. Local scans never touch apps_data.
static const char* scan_request(const char* args, bool* local) {
    if(!args) return NULL;
    *local = strncmp(args, "local:", 6) == 0;
    const char* id = *local ? args + 6 : args;
    return strlen(id) == 32 && strspn(id, "0123456789abcdef") == 32 ? id : NULL;
}

// The request ID is a fresh UUID. Publish only after the SDK writer has closed the file.
static bool publish_scan(Storage* storage, const char* temp, const char* path, bool written) {
    FileInfo info;
    if(written && storage_common_stat(storage, path, &info) == FSE_NOT_EXIST &&
       storage_common_rename(storage, temp, path) == FSE_OK) return true;
    storage_simply_remove(storage, temp);
    return false;
}
