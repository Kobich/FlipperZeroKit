package dev.flipper.internal.rpc

import com.flipperdevices.protobuf.FlipperProto
import dev.flipper.api.model.BleFailure
import dev.flipper.api.model.FlipperRpcException
import dev.flipper.api.model.DeviceScanResult
import dev.flipper.api.model.SavedTagKind
import dev.flipper.api.model.FlipperRpcException.Reason
import dev.flipper.api.model.NfcTagId
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

private const val RPC_TIMEOUT_MS = 5_000L
private const val SCAN_TIMEOUT_MS = 30_000L
private const val READ_FAILURE = "READ_FAILED\n"
private const val TIMEOUT_PAYLOAD = "TIMEOUT\n"
private const val FILE_NOT_FOUND = FlipperProto.CommandStatus.ERROR_STORAGE_NOT_EXIST_VALUE

internal enum class TagScanner(
    val appPath: String,
    val reportPath: String,
    val storageDirectory: String,
    val maxReportBytes: Int,
    val timeoutPath: String = reportPath,
) {
    NFC("/ext/apps/NFC/nfc_uid_scan.fap", "/ext/apps_data/nfc_uid_scan.txt", "nfc-scans", 512),
    RFID(
        "/ext/apps/RFID/rfid_scan.fap",
        "/ext/apps_data/rfid_scan.txt",
        "rfid-scans",
        512,
        "/ext/apps_data/rfid_scan.status",
    ),
}

private val requestIdPattern = Regex("[0-9a-f]{32}")
private val hexPattern = Regex("(?:[0-9A-F]{2})+")
private val rfidPayloadPattern = Regex("Key type: [ -~]+\nData: (?:[0-9A-F]{2})+\n")

internal class CardSaveException : java.io.IOException("Tag read, but saving on Flipper failed")

private class ScanReport(val path: String, val bytes: ByteArray) {
    private val text = bytes.toString(Charsets.US_ASCII)
    val request = text.substringBefore('\n')
    val payload = text.substringAfter('\n', "")

    fun <T : Any> parse(scanner: TagScanner, parseTag: (String) -> T): T? {
        if (!requestIdPattern.matches(request)) malformedReport()
        if (path == scanner.timeoutPath && payload == TIMEOUT_PAYLOAD) return null
        if (path != scanner.reportPath) malformedReport()
        if (scanner == TagScanner.NFC && payload == READ_FAILURE) return null
        // v1 reports contain exactly two identity lines. v2 appends native file metadata.
        val lines = payload.lines()
        if (lines.size <= 3) return parseTag(payload)
        if (lines.last().isNotEmpty()) malformedReport()
        val metadata = lines.drop(2).dropLast(1)
        val nativePath = when (scanner) {
            TagScanner.NFC -> "/ext/nfc/Scan_$request.nfc"
            TagScanner.RFID -> "/ext/lfrfid/Scan_$request.rfid"
        }
        if (metadata.size < 3 || metadata.last() !in setOf("Saved: FAILED", "Saved: $nativePath") ||
            metadata[metadata.lastIndex - 1] !in setOf("Read: FULL", "Read: PARTIAL", "Read: AVAILABLE", "Read: IDENTITY")) {
            malformedReport()
        }
        if (!Regex("Time: [0-9]{1,10}").matches(metadata[metadata.lastIndex - 2])) malformedReport()
        val details = metadata.dropLast(3)
        if (scanner == TagScanner.NFC) {
            val typeA = lines.first() == "ISO14443A"
            if (details.size != (if (typeA) 3 else 1) ||
                !Regex("Protocol: [ -~]+").matches(details.first())) malformedReport()
            if (typeA && (!Regex("ATQA: [0-9A-F]{4}").matches(details[1]) ||
                    !Regex("SAK: [0-9A-F]{2}").matches(details[2]))) malformedReport()
        } else if (details.isNotEmpty()) malformedReport()
        return parseTag(lines[0] + "\n" + lines[1] + "\n")
    }
}

internal suspend fun RpcClient.scanNfcUid(
    saveReport: suspend (request: String, bytes: ByteArray) -> Unit,
    onReportRecovered: () -> Unit = {},
    send: suspend (FlipperProto.Main) -> BleFailure?,
): NfcTagId? = scanTag(TagScanner.NFC, ::parseNfcTagId, saveReport, onReportRecovered, send)

internal suspend fun RpcClient.scanRfid(
    saveReport: suspend (request: String, bytes: ByteArray) -> Unit,
    onReportRecovered: () -> Unit = {},
    send: suspend (FlipperProto.Main) -> BleFailure?,
): Boolean = scanTag(TagScanner.RFID, ::validateRfidPayload, saveReport, onReportRecovered, send) != null

private suspend fun RpcClient.checkScanner(
    scanner: TagScanner,
    send: suspend (FlipperProto.Main) -> BleFailure?,
) {
    val app = stat(scanner.appPath, RPC_TIMEOUT_MS, send)
    if (app.isDirectory || app.sizeBytes == 0L) {
        throw FlipperRpcException(Reason.REMOTE_ERROR, "Invalid ${scanner.name} scanner file",
            statusCode = FILE_NOT_FOUND)
    }
    if (isAppRunning(RPC_TIMEOUT_MS, send)) {
        throw FlipperRpcException(Reason.REMOTE_ERROR, "An app is already running on the Flipper",
            statusCode = FlipperProto.CommandStatus.ERROR_APP_SYSTEM_LOCKED_VALUE)
    }
}

internal suspend fun RpcClient.scanOnFlipper(
    kind: SavedTagKind,
    send: suspend (FlipperProto.Main) -> BleFailure?,
): DeviceScanResult {
    val scanner = when (kind) {
        SavedTagKind.NFC -> TagScanner.NFC
        SavedTagKind.RFID -> TagScanner.RFID
    }
    checkScanner(scanner, send)
    val id = UUID.randomUUID().toString().replace("-", "")
    startApp(scanner.appPath, "local:$id", RPC_TIMEOUT_MS, send)
    withTimeoutOrNull(SCAN_TIMEOUT_MS) {
        do {
            delay(500L)
        } while (isAppRunning(RPC_TIMEOUT_MS, send))
        true
    } ?: throw FlipperRpcException(Reason.TIMEOUT, "Scanner still running")

    suspend fun published(path: String): Boolean = try {
        val file = stat(path, RPC_TIMEOUT_MS, send)
        !file.isDirectory && file.sizeBytes > 0
    } catch (error: FlipperRpcException) {
        if (error.statusCode != FILE_NOT_FOUND) throw error
        false
    }

    val path = when (kind) {
        SavedTagKind.NFC -> "/ext/nfc/Scan_$id.nfc"
        SavedTagKind.RFID -> "/ext/lfrfid/Scan_$id.rfid"
    }
    return when {
        published(path) -> DeviceScanResult.SAVED
        kind == SavedTagKind.NFC && published("/ext/nfc/Partial_$id.nfc") -> DeviceScanResult.LIMITED
        else -> DeviceScanResult.NOT_SAVED
    }
}

private suspend fun <T : Any> RpcClient.scanTag(
    scanner: TagScanner,
    parseTag: (String) -> T,
    saveReport: suspend (request: String, bytes: ByteArray) -> Unit,
    onReportRecovered: () -> Unit,
    send: suspend (FlipperProto.Main) -> BleFailure?,
): T? {
    checkScanner(scanner, send)
    val previous = readScanReport(scanner.reportPath, scanner, send)
    if (previous != null) {
        val previousTag = try {
            previous.parse(scanner, parseTag)
        } catch (error: FlipperRpcException) {
            // The original NFC FAP replaces malformed reports. The RFID FAP preserves them.
            if (scanner == TagScanner.RFID) throw error
            null
        }
        if (previousTag != null) {
            saveReport(previous.request, previous.bytes)
            onReportRecovered()
            if (scanner == TagScanner.RFID) {
                try {
                    deleteFile(previous.path, send)
                } catch (error: FlipperRpcException) {
                    if (error.statusCode != FILE_NOT_FOUND) throw error
                }
            }
        }
    }
    val request = UUID.randomUUID().toString().replace("-", "")
    startApp(scanner.appPath, request, RPC_TIMEOUT_MS, send)
    val report = withTimeoutOrNull(SCAN_TIMEOUT_MS) { awaitScanReport(scanner, request, send) }
        ?: throw FlipperRpcException(Reason.TIMEOUT, "Flipper did not return a ${scanner.name} scan result")
    val tag = report.parse(scanner, parseTag)
    if (tag != null) saveReport(request, report.bytes)

    withTimeoutOrNull(1_000L) {
        try {
            deleteFile(report.path, send)
        } catch (_: FlipperRpcException) {
            // A valid scan remains usable even if the temporary result cannot be removed.
        }
    }
    if (report.payload == READ_FAILURE) throw FlipperRpcException(Reason.REMOTE_ERROR, "NFC read failed")
    if (report.payload.endsWith("Saved: FAILED\n")) throw CardSaveException()
    return tag
}

private suspend fun RpcClient.awaitScanReport(
    scanner: TagScanner,
    request: String,
    send: suspend (FlipperProto.Main) -> BleFailure?,
): ScanReport {
    while (true) {
        // A report may become visible before the FAP finishes writing it.
        if (!isAppRunning(RPC_TIMEOUT_MS, send)) {
            val report = readScanReport(scanner.reportPath, scanner, send)
            if (report != null && report.request == request) return report
            if (scanner.timeoutPath != scanner.reportPath) {
                val timeout = readScanReport(scanner.timeoutPath, scanner, send)
                if (timeout != null && timeout.request == request) return timeout
            }
        }
        delay(500L)
    }
}

private suspend fun RpcClient.readScanReport(
    path: String,
    scanner: TagScanner,
    send: suspend (FlipperProto.Main) -> BleFailure?,
): ScanReport? {
    return try {
        val file = stat(path, RPC_TIMEOUT_MS, send)
        val limit = scanner.maxReportBytes
        if (file.isDirectory || file.sizeBytes !in 1L..limit.toLong()) {
            if (scanner == TagScanner.NFC) return null
            malformedReport()
        }
        val data = ByteArrayOutputStream(limit)
        readFile(path, RPC_TIMEOUT_MS, send) { chunk ->
            if (chunk.size > limit - data.size()) malformedReport()
            data.write(chunk)
        }
        if (scanner == TagScanner.RFID && data.size().toLong() != file.sizeBytes) malformedReport()
        ScanReport(path, data.toByteArray())
    } catch (error: FlipperRpcException) {
        // The FAP may remove a previous result between Stat and Read.
        if (error.statusCode != FILE_NOT_FOUND) throw error
        null
    }
}

private fun parseNfcTagId(payload: String): NfcTagId {
    val fields = payload.split('\n')
    if (fields.size != 3 || fields.last().isNotEmpty()) malformedReport()
    val technology = NfcTagId.Technology.entries.firstOrNull { it.name == fields[0] } ?: malformedReport()
    val uid = fields[1]
    val byteCount = when (technology) {
        NfcTagId.Technology.ISO14443A -> setOf(4, 7, 10)
        NfcTagId.Technology.ISO14443B -> setOf(4)
        NfcTagId.Technology.ISO15693, NfcTagId.Technology.FELICA, NfcTagId.Technology.ST25TB -> setOf(8)
    }
    if (uid.length / 2 !in byteCount || !hexPattern.matches(uid)) {
        malformedReport()
    }
    return NfcTagId(technology, uid)
}

private fun validateRfidPayload(payload: String) {
    if (!rfidPayloadPattern.matches(payload)) malformedReport()
}

private fun malformedReport(): Nothing =
    throw FlipperRpcException(Reason.UNEXPECTED_RESPONSE, "Invalid tag scan result")
