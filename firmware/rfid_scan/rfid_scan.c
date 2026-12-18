#include <furi.h>
#include <lfrfid/lfrfid_worker.h>
#include <storage/storage.h>
#include <stdlib.h>
#include <lfrfid/lfrfid_dict_file.h>
#include "../scan_display.h"
#include <furi_hal_rtc.h>
#include <string.h>

#define REPORT_PATH EXT_PATH("apps_data/rfid_scan.txt")
#define STATUS_PATH EXT_PATH("apps_data/rfid_scan.status")
#define SCAN_MS     12000U
#define TAG_FOUND   1U
#define REPORT_MAX  512U

typedef struct {
    FuriEventFlag* events;
    ProtocolId protocol;
} ScanContext;

static void on_read(LFRFIDWorkerReadResult result, ProtocolId protocol, void* context) {
    if(result == LFRFIDWorkerReadDone) {
        ScanContext* scan = context;
        scan->protocol = protocol;
        furi_event_flag_set(scan->events, TAG_FOUND);
    }
}

static ProtocolId scan_tag(ProtocolDict* dict) {
    ScanContext scan = {.events = furi_event_flag_alloc(), .protocol = PROTOCOL_NO};
    LFRFIDWorker* worker = lfrfid_worker_alloc(dict);
    lfrfid_worker_start_thread(worker);
    lfrfid_worker_read_start(worker, LFRFIDWorkerReadTypeAuto, on_read, &scan);
    furi_event_flag_wait(scan.events, TAG_FOUND, FuriFlagWaitAny, furi_ms_to_ticks(SCAN_MS));
    lfrfid_worker_stop(worker);
    lfrfid_worker_stop_thread(worker);
    lfrfid_worker_free(worker);
    furi_event_flag_free(scan.events);
    return scan.protocol;
}

static void append_tag(FuriString* report, ProtocolDict* dict, ProtocolId protocol) {
    const size_t size = protocol_dict_get_data_size(dict, protocol);
    uint8_t* data = malloc(size);
    protocol_dict_get_data(dict, protocol, data, size);
    furi_string_cat_printf(report, "Key type: %s\nData: ", protocol_dict_get_name(dict, protocol));
    for(size_t i = 0; i < size; ++i) {
        if(report) furi_string_cat_printf(report, "%02X", (unsigned)data[i]);
    }
    furi_string_push_back(report, '\n');
    free(data);
}

static bool write_new_file(Storage* storage, const char* path, const FuriString* text) {
    const size_t size = furi_string_size(text);
    if(size > REPORT_MAX) return false;
    File* file = storage_file_alloc(storage);
    // CREATE_NEW protects a pending report even if it appeared after the initial Stat.
    bool created = storage_file_open(file, path, FSAM_WRITE, FSOM_CREATE_NEW);
    bool ok = false;
    if(created) {
        ok = storage_file_write(file, furi_string_get_cstr(text), size) == size;
        ok = storage_file_close(file) && ok;
    }
    storage_file_free(file);
    if(created && !ok) storage_common_remove(storage, path);
    return ok;
}

int32_t rfid_scan_app(void* args) {
    bool local = false;
    const char* request = scan_request(args, &local);
    if(!request) return -1;

    Storage* storage = furi_record_open(RECORD_STORAGE);
    FileInfo info;
    if(!local && (!storage_simply_mkdir(storage, EXT_PATH("apps_data")) ||
       storage_common_stat(storage, REPORT_PATH, &info) != FSE_NOT_EXIST ||
       !storage_simply_remove(storage, STATUS_PATH))) {
        furi_record_close(RECORD_STORAGE);
        return -1;
    }

    ProtocolDict* dict = protocol_dict_alloc(lfrfid_protocols, LFRFIDProtocolMax);
    ScanDisplay display;
    scan_display_open(&display, "RFID 125 kHz");
    const ProtocolId protocol = scan_tag(dict);
    const char* status = "No tag found";
    FuriString* report = local ? NULL : furi_string_alloc_printf("%s\n", request);
    const char* path = STATUS_PATH;
    if(protocol == PROTOCOL_NO) {
        if(report) furi_string_cat_str(report, "TIMEOUT\n");
    } else {
        if(report) append_tag(report, dict, protocol);
        FuriString* destination = furi_string_alloc_printf(EXT_PATH("lfrfid/Scan_%s.rfid"), request);
        const char* filename = furi_string_get_cstr(destination);
        FuriString* temp = furi_string_alloc_printf("%s.tmp", filename);
        const char* staging = furi_string_get_cstr(temp);
        bool saved = storage_simply_mkdir(storage, EXT_PATH("lfrfid")) &&
                     storage_common_stat(storage, staging, &info) == FSE_NOT_EXIST &&
                     publish_scan(storage, staging, filename, lfrfid_dict_file_save(dict, protocol, staging));
        if(report) furi_string_cat_printf(report, "Time: %lu\n", (unsigned long)furi_hal_rtc_get_timestamp());
        if(report) furi_string_cat_printf(report, "Read: FULL\nSaved: %s\n", saved ? filename : "FAILED");
        status = saved ? "Saved in RFID" : "SD save failed";
        furi_string_free(temp);
        furi_string_free(destination);
        path = REPORT_PATH;
    }
    const bool ok = local || write_new_file(storage, path, report);
    scan_display_close(&display, ok ? status : "Report failed");
    if(report) furi_string_free(report);
    protocol_dict_free(dict);
    furi_record_close(RECORD_STORAGE);
    return ok ? 0 : -1;
}
