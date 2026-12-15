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

internal const val NFC_SCANNER_PATH = "/ext/apps/NFC/nfc_uid_scan.fap"
private const val RESULT_PATH = "/ext/apps_data/nfc_uid_scan.txt"
private const val MAX_RESULT_BYTES = 80
private const val RPC_TIMEOUT_MS = 5_000L

private sealed interface ScanReport {
    data class Tag(val id: NfcTagId) : ScanReport
    data object NoTag : ScanReport
}

internal suspend fun RpcClient.scanNfcUid(send: suspend (FlipperProto.Main) -> BleFailure?): NfcTagId? {
    val app = stat(NFC_SCANNER_PATH, RPC_TIMEOUT_MS, send)
    if (app.isDirectory || app.sizeBytes == 0L) {
        throw FlipperRpcException(Reason.REMOTE_ERROR, "Invalid NFC scanner file",
            statusCode = FlipperProto.CommandStatus.ERROR_STORAGE_NOT_EXIST_VALUE)
    }
    val request = UUID.randomUUID().toString().replace("-", "")
    startApp(NFC_SCANNER_PATH, request, RPC_TIMEOUT_MS, send)
    val report = withTimeoutOrNull(20_000L) { awaitScanReport(request, send) }
        ?: throw FlipperRpcException(Reason.TIMEOUT, "Flipper did not return an NFC scan result")

    // The FAP also replaces its result on the next launch if the link drops before cleanup.
    withTimeoutOrNull(1_000L) {
        try {
            deleteFile(RESULT_PATH, send)
        } catch (_: FlipperRpcException) {
            // A valid scan remains usable even if the temporary result cannot be removed.
        }
    }
    return (report as? ScanReport.Tag)?.id
}

private suspend fun RpcClient.awaitScanReport(request: String, send: suspend (FlipperProto.Main) -> BleFailure?): ScanReport {
    while (true) {
        val file = try {
            stat(RESULT_PATH, RPC_TIMEOUT_MS, send)
        } catch (error: FlipperRpcException) {
            if (error.statusCode != FlipperProto.CommandStatus.ERROR_STORAGE_NOT_EXIST_VALUE) throw error
            delay(500L)
            continue
        }
        if (file.isDirectory || file.sizeBytes !in 1L..MAX_RESULT_BYTES.toLong()) malformedReport()
        val data = ByteArrayOutputStream(MAX_RESULT_BYTES)
        try {
            readFile(RESULT_PATH, RPC_TIMEOUT_MS, send) { chunk ->
                if (chunk.size > MAX_RESULT_BYTES - data.size()) malformedReport()
                data.write(chunk)
            }
        } catch (error: FlipperRpcException) {
            // The FAP may remove a previous result between Stat and Read.
            if (error.statusCode != FlipperProto.CommandStatus.ERROR_STORAGE_NOT_EXIST_VALUE) throw error
            delay(500L)
            continue
        }
        val text = data.toString(Charsets.US_ASCII.name())
        if (text.substringBefore('\n') == request) {
            if (text == "$request\nTIMEOUT\n") return ScanReport.NoTag
            return ScanReport.Tag(parseNfcTagId(text.substringAfter('\n')))
        }
        delay(500L)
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
    if (uid.length % 2 != 0 || uid.length / 2 !in byteCount || uid.any { it !in '0'..'9' && it !in 'A'..'F' }) {
        malformedReport()
    }
    return NfcTagId(technology, uid)
}

private fun malformedReport(): Nothing =
    throw FlipperRpcException(Reason.UNEXPECTED_RESPONSE, "Invalid NFC scan result")
