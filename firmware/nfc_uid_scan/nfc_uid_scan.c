#include <furi.h>
#include <nfc/nfc.h>
#include <nfc/nfc_device.h>
#include <nfc/nfc_poller.h>
#include <nfc/protocols/iso14443_3a/iso14443_3a_poller.h>
#include <nfc/protocols/iso14443_3b/iso14443_3b_poller.h>
#include <nfc/protocols/iso15693_3/iso15693_3_poller.h>
#include <storage/storage.h>
#include <stdio.h>
#include <string.h>

#define RESULT_PATH EXT_PATH("apps_data/nfc_uid_scan.txt")
#define TEMP_PATH   EXT_PATH("apps_data/nfc_uid_scan.tmp")
#define UID_MAX     10
#define TAG_FOUND   1U
#define SCAN_MS     12000U
#define POLL_MS     350U

typedef struct {
    NfcPoller* poller;
    NfcDevice* device;
    FuriEventFlag* events;
    uint8_t uid[UID_MAX];
    size_t uid_len;
} ScanContext;

static bool event_is_ready(NfcGenericEvent event) {
    switch(event.protocol) {
    case NfcProtocolIso14443_3a:
        return ((const Iso14443_3aPollerEvent*)event.event_data)->type ==
               Iso14443_3aPollerEventTypeReady;
    case NfcProtocolIso14443_3b:
        return ((const Iso14443_3bPollerEvent*)event.event_data)->type ==
               Iso14443_3bPollerEventTypeReady;
    case NfcProtocolIso15693_3:
        return ((const Iso15693_3PollerEvent*)event.event_data)->type ==
               Iso15693_3PollerEventTypeReady;
    default:
        return false;
    }
}

static NfcCommand on_poll(NfcGenericEvent event, void* context) {
    ScanContext* scan = context;
    if(!event_is_ready(event)) return NfcCommandContinue;

    nfc_device_set_data(scan->device, event.protocol, nfc_poller_get_data(scan->poller));
    size_t uid_len = 0;
    const uint8_t* uid = nfc_device_get_uid(scan->device, &uid_len);
    if(!uid || uid_len == 0 || uid_len > sizeof(scan->uid)) return NfcCommandContinue;

    memcpy(scan->uid, uid, uid_len);
    scan->uid_len = uid_len;
    furi_event_flag_set(scan->events, TAG_FOUND);
    return NfcCommandStop;
}

static const char* scan_uid(ScanContext* scan, Nfc* nfc) {
    static const struct {
        NfcProtocol protocol;
        const char* name;
    } technologies[] = {
        {NfcProtocolIso14443_3a, "ISO14443A"},
        {NfcProtocolIso14443_3b, "ISO14443B"},
        {NfcProtocolIso15693_3, "ISO15693"},
    };
    const uint32_t started = furi_get_tick();
    const uint32_t budget = furi_ms_to_ticks(SCAN_MS);
    for(size_t i = 0; furi_get_tick() - started < budget; i = (i + 1) % COUNT_OF(technologies)) {
        scan->poller = nfc_poller_alloc(nfc, technologies[i].protocol);
        furi_event_flag_clear(scan->events, TAG_FOUND);
        nfc_poller_start(scan->poller, on_poll, scan);
        furi_event_flag_wait(scan->events, TAG_FOUND, FuriFlagWaitAny, furi_ms_to_ticks(POLL_MS));
        nfc_poller_stop(scan->poller);
        nfc_poller_free(scan->poller);
        if(scan->uid_len != 0) return technologies[i].name;
    }
    return NULL;
}

static bool write_result(Storage* storage, const char* request, const char* technology, const ScanContext* scan) {
    static const char digits[] = "0123456789ABCDEF";
    char hex[UID_MAX * 2 + 1] = {0};
    for(size_t i = 0; i < scan->uid_len; ++i) {
        hex[i * 2] = digits[scan->uid[i] >> 4];
        hex[i * 2 + 1] = digits[scan->uid[i] & 15];
    }
    char result[80];
    int length = technology ? snprintf(result, sizeof(result), "%s\n%s\n%s\n", request, technology, hex) :
                              snprintf(result, sizeof(result), "%s\nTIMEOUT\n", request);
    if(length < 0 || (size_t)length >= sizeof(result)) return false;
    File* file = storage_file_alloc(storage);
    bool ok = storage_file_open(file, TEMP_PATH, FSAM_WRITE, FSOM_CREATE_ALWAYS) &&
              storage_file_write(file, result, (size_t)length) == (size_t)length;
    ok = storage_file_close(file) && ok;
    storage_file_free(file);
    if(ok) ok = storage_common_rename(storage, TEMP_PATH, RESULT_PATH) == FSE_OK;
    if(!ok) storage_common_remove(storage, TEMP_PATH);
    return ok;
}

int32_t nfc_uid_scan_app(void* args) {
    const char* request = args;
    if(!request || strlen(request) != 32 || strspn(request, "0123456789abcdef") != 32) return -1;

    Storage* storage = furi_record_open(RECORD_STORAGE);
    storage_common_mkdir(storage, EXT_PATH("apps_data"));
    storage_common_remove(storage, RESULT_PATH);
    Nfc* nfc = nfc_alloc();
    ScanContext scan = {.device = nfc_device_alloc(), .events = furi_event_flag_alloc()};
    const char* technology = scan_uid(&scan, nfc);
    bool ok = write_result(storage, request, technology, &scan);
    furi_event_flag_free(scan.events);
    nfc_device_free(scan.device);
    nfc_free(nfc);
    furi_record_close(RECORD_STORAGE);
    return ok ? 0 : -1;
}
