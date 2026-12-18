#include "../scan_display.h"
#include <furi_hal_rtc.h>
#include <nfc/nfc_scanner.h>
#include <nfc/nfc_poller.h>
#include <nfc/nfc_device.h>
#include <nfc/protocols/iso14443_3a/iso14443_3a_poller.h>
#include <nfc/protocols/iso14443_3b/iso14443_3b_poller.h>
#include <nfc/protocols/iso14443_4a/iso14443_4a_poller.h>
#include <nfc/protocols/iso14443_4b/iso14443_4b_poller.h>
#include <nfc/protocols/iso15693_3/iso15693_3_poller.h>
#include <nfc/protocols/mf_ultralight/mf_ultralight_poller.h>
#include <nfc/protocols/mf_desfire/mf_desfire_poller.h>
#include <nfc/protocols/mf_plus/mf_plus_poller.h>
#include <nfc/protocols/slix/slix_poller.h>
#include <nfc/protocols/st25tb/st25tb_poller.h>
#include <nfc/protocols/felica/felica_poller.h>
#include <string.h>

#define RESULT_PATH EXT_PATH("apps_data/nfc_uid_scan.txt")
#define TEMP_PATH EXT_PATH("apps_data/nfc_uid_scan.tmp")
#define DETECTED 1U
#define READ_DONE 2U

typedef struct {
    NfcProtocol protocol;
    NfcPoller* poller;
    NfcDevice* device;
    FuriEventFlag* events;
    const char* level;
} ScanContext;

static void detected(NfcScannerEvent event, void* context) {
    ScanContext* scan = context;
    if(event.data.protocol_num && scan->protocol == NfcProtocolInvalid) {
        scan->protocol = event.data.protocols[0];
        furi_event_flag_set(scan->events, DETECTED);
    }
}

static NfcCommand on_poll(NfcGenericEvent event, void* context) {
    ScanContext* scan = context;
    bool ready = false;
    switch(event.protocol) {
    case NfcProtocolIso14443_3a:
        ready = ((Iso14443_3aPollerEvent*)event.event_data)->type == Iso14443_3aPollerEventTypeReady;
        break;
    case NfcProtocolIso14443_3b:
        ready = ((Iso14443_3bPollerEvent*)event.event_data)->type == Iso14443_3bPollerEventTypeReady;
        break;
    case NfcProtocolIso14443_4a:
        ready = ((Iso14443_4aPollerEvent*)event.event_data)->type == Iso14443_4aPollerEventTypeReady;
        break;
    case NfcProtocolIso14443_4b:
        ready = ((Iso14443_4bPollerEvent*)event.event_data)->type == Iso14443_4bPollerEventTypeReady;
        break;
    case NfcProtocolIso15693_3:
        ready = ((Iso15693_3PollerEvent*)event.event_data)->type == Iso15693_3PollerEventTypeReady;
        break;
    case NfcProtocolSlix:
        ready = ((SlixPollerEvent*)event.event_data)->type == SlixPollerEventTypeReady;
        break;
    case NfcProtocolMfUltralight: {
        MfUltralightPollerEvent* ul = event.event_data;
        if(ul->type == MfUltralightPollerEventTypeAuthRequest) ul->data->auth_context.skip_auth = true;
        ready = ul->type == MfUltralightPollerEventTypeReadSuccess;
        if(ready) scan->level = mf_ultralight_is_all_data_read(nfc_poller_get_data(scan->poller)) ?
                                    "FULL" : "PARTIAL";
        break;
    }
    case NfcProtocolMfDesfire:
        ready = ((MfDesfirePollerEvent*)event.event_data)->type == MfDesfirePollerEventTypeReadSuccess;
        break;
    case NfcProtocolMfPlus:
        ready = ((MfPlusPollerEvent*)event.event_data)->type == MfPlusPollerEventTypeReadSuccess;
        break;
    case NfcProtocolSt25tb: {
        St25tbPollerEvent* st = event.event_data;
        if(st->type == St25tbPollerEventTypeRequestMode) st->data->mode_request.mode = St25tbPollerModeRead;
        ready = st->type == St25tbPollerEventTypeSuccess;
        break;
    }
    case NfcProtocolFelica: {
        FelicaPollerEvent* felica = event.event_data;
        if(felica->type == FelicaPollerEventTypeRequestAuthContext)
            felica->data->auth_context->skip_auth = true;
        ready = felica->type == FelicaPollerEventTypeReady ||
                felica->type == FelicaPollerEventTypeIncomplete;
        if(felica->type == FelicaPollerEventTypeIncomplete) scan->level = "PARTIAL";
        break;
    }
    default:
        return NfcCommandStop;
    }
    if(!ready) return NfcCommandContinue;
    nfc_device_set_data(scan->device, event.protocol, nfc_poller_get_data(scan->poller));
    furi_event_flag_set(scan->events, READ_DONE);
    return NfcCommandStop;
}

static bool wait_for(ScanContext* scan, uint32_t flag, uint32_t ms) {
    return furi_event_flag_wait(scan->events, flag, FuriFlagWaitAny, furi_ms_to_ticks(ms)) == flag;
}

static bool read_tag(ScanContext* scan, Nfc* nfc) {
    NfcScanner* scanner = nfc_scanner_alloc(nfc);
    nfc_scanner_start(scanner, detected, scan);
    bool found = wait_for(scan, DETECTED, 12000);
    nfc_scanner_stop(scanner);
    nfc_scanner_free(scanner);
    if(!found) return false;

    // Protected Classic sectors require the interactive reader. Keep the public card identity.
    NfcProtocol reader = scan->protocol;
    if(reader == NfcProtocolMfClassic) reader = NfcProtocolIso14443_3a;
    if(reader == NfcProtocolIso14443_3a || reader == NfcProtocolIso14443_3b ||
       reader == NfcProtocolIso14443_4a || reader == NfcProtocolIso14443_4b)
        scan->level = "IDENTITY";
    scan->poller = nfc_poller_alloc(nfc, reader);
    nfc_poller_start(scan->poller, on_poll, scan);
    bool read = wait_for(scan, READ_DONE, 7000);
    nfc_poller_stop(scan->poller);
    nfc_poller_free(scan->poller);
    return read;
}

static void append_identity(ScanContext* scan, FuriString* report) {
    NfcProtocol base = scan->protocol;
    while(nfc_protocol_get_parent(base) != NfcProtocolInvalid) base = nfc_protocol_get_parent(base);
    const char* technology = "ISO14443A";
    switch(base) {
    case NfcProtocolIso14443_3b: technology = "ISO14443B"; break;
    case NfcProtocolIso15693_3: technology = "ISO15693"; break;
    case NfcProtocolFelica: technology = "FELICA"; break;
    case NfcProtocolSt25tb: technology = "ST25TB"; break;
    default: break;
    }
    furi_string_cat_printf(report, "%s\n", technology);
    size_t size;
    const uint8_t* uid = nfc_device_get_uid(scan->device, &size);
    for(size_t i = 0; i < size; i++) furi_string_cat_printf(report, "%02X", uid[i]);
    furi_string_cat_printf(report, "\nProtocol: %s\n", nfc_device_get_protocol_name(scan->protocol));
    if(base == NfcProtocolIso14443_3a) {
        const Iso14443_3aData* data = nfc_device_get_data(scan->device, base);
        uint8_t atqa[2];
        iso14443_3a_get_atqa(data, atqa);
        furi_string_cat_printf(report, "ATQA: %02X%02X\nSAK: %02X\n",
                               atqa[1], atqa[0], iso14443_3a_get_sak(data));
    }
}

static bool save_card(Storage* storage, ScanContext* scan, const char* request, FuriString* report) {
    bool limited = !report && (strcmp(scan->level, "IDENTITY") == 0 || strcmp(scan->level, "PARTIAL") == 0);
    FuriString* path = furi_string_alloc_printf(
        EXT_PATH("nfc/%s_%s.nfc"), limited ? "Partial" : "Scan", request);
    const char* filename = furi_string_get_cstr(path);
    FuriString* temp = furi_string_alloc_printf("%s.tmp", filename);
    const char* staging = furi_string_get_cstr(temp);
    FileInfo info;
    bool saved = storage_simply_mkdir(storage, EXT_PATH("nfc")) &&
                 storage_common_stat(storage, staging, &info) == FSE_NOT_EXIST &&
                 publish_scan(storage, staging, filename, nfc_device_save(scan->device, staging));
    if(report) furi_string_cat_printf(report, "Time: %lu\n", (unsigned long)furi_hal_rtc_get_timestamp());
    if(report) furi_string_cat_printf(report, "Read: %s\nSaved: %s\n", scan->level, saved ? filename : "FAILED");
    furi_string_free(temp);
    furi_string_free(path);
    return saved;
}

static bool write_report(Storage* storage, FuriString* report) {
    File* file = storage_file_alloc(storage);
    size_t size = furi_string_size(report);
    bool ok = storage_file_open(file, TEMP_PATH, FSAM_WRITE, FSOM_CREATE_ALWAYS) &&
              storage_file_write(file, furi_string_get_cstr(report), size) == size;
    ok = storage_file_close(file) && ok;
    storage_file_free(file);
    if(ok) ok = storage_common_rename(storage, TEMP_PATH, RESULT_PATH) == FSE_OK;
    if(!ok) storage_simply_remove(storage, TEMP_PATH);
    return ok;
}

int32_t nfc_uid_scan_app(void* args) {
    bool local = false;
    const char* request = scan_request(args, &local);
    if(!request) return -1;
    Storage* storage = furi_record_open(RECORD_STORAGE);
    if(!local) {
        storage_simply_mkdir(storage, EXT_PATH("apps_data"));
        storage_simply_remove(storage, RESULT_PATH);
    }
    ScanDisplay display;
    scan_display_open(&display, "NFC");
    Nfc* nfc = nfc_alloc();
    ScanContext scan = {.protocol = NfcProtocolInvalid, .device = nfc_device_alloc(),
                        .events = furi_event_flag_alloc(), .level = "AVAILABLE"};
    FuriString* report = local ? NULL : furi_string_alloc_printf("%s\n", request);
    const char* status = "No tag found";
    if(read_tag(&scan, nfc)) {
        if(report) append_identity(&scan, report);
        if(!save_card(storage, &scan, request, report)) {
            status = "SD save failed";
        } else if(strcmp(scan.level, "IDENTITY") == 0) {
            status = "Saved: identity only";
        } else if(strcmp(scan.level, "PARTIAL") == 0) {
            status = "Saved: partial read";
        } else {
            status = "Saved in NFC";
        }
    } else {
        bool timed_out = scan.protocol == NfcProtocolInvalid;
        if(!timed_out) status = "Read failed";
        if(report) furi_string_cat_str(report, timed_out ? "TIMEOUT\n" : "READ_FAILED\n");
    }
    bool ok = local || write_report(storage, report);
    if(report) furi_string_free(report);
    furi_event_flag_free(scan.events);
    nfc_device_free(scan.device);
    nfc_free(nfc);
    scan_display_close(&display, ok ? status : "Report failed");
    furi_record_close(RECORD_STORAGE);
    return ok ? 0 : -1;
}
