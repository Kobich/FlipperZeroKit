package dev.flipper.internal.rpc

import com.flipperdevices.protobuf.FlipperProto
import dev.flipper.api.model.BleFailure
import dev.flipper.api.model.FlipperRpcException
import dev.flipper.api.model.FlipperRpcException.Reason
import dev.flipper.api.model.NfcTagId
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

private const val RPC_TIMEOUT_MS = 5_000L
private const val SCAN_TIMEOUT_MS = 20_000L
private const val TIMEOUT_PAYLOAD = "TIMEOUT\n"
private const val FILE_NOT_FOUND = FlipperProto.CommandStatus.ERROR_STORAGE_NOT_EXIST_VALUE

internal enum class TagScanner(
    val appPath: String,
    val reportPath: String,
    val storageDirectory: String,
    val maxReportBytes: Int,
    val timeoutPath: String = reportPath,
) {
    NFC("/ext/apps/NFC/nfc_uid_scan.fap", "/ext/apps_data/nfc_uid_scan.txt", "nfc-scans", 80),
    RFID(
        "/ext/apps/RFID/rfid_scan.fap",
        "/ext/apps_data/rfid_scan.txt",
        "rfid-scans",
        256,
        "/ext/apps_data/rfid_scan.status",
    ),
}

private val requestIdPattern = Regex("[0-9a-f]{32}")
private val hexPattern = Regex("(?:[0-9A-F]{2})+")
private val rfidPayloadPattern = Regex("Key type: [ -~]+\nData: (?:[0-9A-F]{2})+\n")

private class ScanReport(val path: String, val bytes: ByteArray) {
    private val text = bytes.toString(Charsets.US_ASCII)
    val request = text.substringBefore('\n')
    val payload = text.substringAfter('\n', "")

    fun <T : Any> parse(scanner: TagScanner, parseTag: (String) -> T): T? {
        if (!requestIdPattern.matches(request)) malformedReport()
        if (path == scanner.timeoutPath && payload == TIMEOUT_PAYLOAD) return null
        if (path != scanner.reportPath) malformedReport()
        return parseTag(payload)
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

private suspend fun <T : Any> RpcClient.scanTag(
    scanner: TagScanner,
    parseTag: (String) -> T,
    saveReport: suspend (request: String, bytes: ByteArray) -> Unit,
    onReportRecovered: () -> Unit,
    send: suspend (FlipperProto.Main) -> BleFailure?,
): T? {
    val app = stat(scanner.appPath, RPC_TIMEOUT_MS, send)
    if (app.isDirectory || app.sizeBytes == 0L) {
        throw FlipperRpcException(Reason.REMOTE_ERROR, "Invalid ${scanner.name} scanner file",
            statusCode = FILE_NOT_FOUND)
    }
    if (isAppRunning(RPC_TIMEOUT_MS, send)) {
        throw FlipperRpcException(Reason.REMOTE_ERROR, "An app is already running on the Flipper",
            statusCode = FlipperProto.CommandStatus.ERROR_APP_SYSTEM_LOCKED_VALUE)
    }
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
    return tag
}

private suspend fun RpcClient.awaitScanReport(
    scanner: TagScanner,
    request: String,
    send: suspend (FlipperProto.Main) -> BleFailure?,
): ScanReport {
    while (true) {
        // RFID writes directly to a new file. Wait until the FAP has closed it and exited.
        if (scanner == TagScanner.NFC || !isAppRunning(RPC_TIMEOUT_MS, send)) {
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
        NfcTagId.Technology.ISO15693 -> setOf(8)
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
