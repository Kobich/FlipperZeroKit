package dev.flipper.internal.rpc

import com.flipperdevices.protobuf.FlipperProto.CommandStatus
import com.flipperdevices.protobuf.FlipperProto.Empty
import com.flipperdevices.protobuf.FlipperProto.Main
import com.flipperdevices.protobuf.storage.StorageProto
import com.google.protobuf.ByteString
import dev.flipper.api.model.FlipperRpcException
import dev.flipper.api.model.NfcTagId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NfcUidScanTest {
    @Test fun ignoresStaleResultAndPreservesLeadingZeroes() = runBlocking {
        val device = ScannerDevice(reply = "ISO14443A\n003412AB\n", staleFirst = true)
        assertEquals(NfcTagId(NfcTagId.Technology.ISO14443A, "003412AB"), device.scan())
        assertEquals(2, device.reads)
        assertTrue(device.deleted)
    }

    @Test fun explicitNoTagDiffersFromMalformedResult() = runBlocking {
        val noTag = ScannerDevice(reply = "TIMEOUT\n")
        assertNull(noTag.scan())
        assertTrue(noTag.deleted)

        val malformed = ScannerDevice(reply = "ISO15693\n003412AB\n")
        val error = runCatching { malformed.scan() }.exceptionOrNull() as FlipperRpcException
        assertEquals(FlipperRpcException.Reason.UNEXPECTED_RESPONSE, error.reason)
        assertFalse(malformed.deleted)
    }

    private class ScannerDevice(private val reply: String, private val staleFirst: Boolean = false) {
        private var commandId = 0
        private val client = RpcClient { ++commandId }
        private var token = ""
        var reads = 0
            private set
        var deleted = false
            private set

        suspend fun scan() = client.scanNfcUid { request ->
            val response = Main.newBuilder().setCommandId(request.commandId).setCommandStatus(CommandStatus.OK)
            when {
                request.hasStorageStatRequest() -> {
                    val size = if (request.storageStatRequest.path == NFC_SCANNER_PATH) 100 else payload().length
                    response.setStorageStatResponse(StorageProto.StatResponse.newBuilder()
                        .setFile(StorageProto.File.newBuilder().setSize(size)))
                }
                request.hasAppStartRequest() -> {
                    assertEquals(NFC_SCANNER_PATH, request.appStartRequest.name)
                    token = request.appStartRequest.args
                    assertTrue(token.matches(Regex("[0-9a-f]{32}")))
                    response.setEmpty(Empty.getDefaultInstance())
                }
                request.hasStorageReadRequest() -> {
                    response.setStorageReadResponse(StorageProto.ReadResponse.newBuilder()
                        .setFile(StorageProto.File.newBuilder().setData(ByteString.copyFromUtf8(payload()))))
                    reads++
                }
                request.hasStorageDeleteRequest() -> {
                    assertEquals("/ext/apps_data/nfc_uid_scan.txt", request.storageDeleteRequest.path)
                    deleted = true
                    response.setEmpty(Empty.getDefaultInstance())
                }
                else -> error("Unexpected request ${request.contentCase}")
            }
            client.onMessage(response.build())
            null
        }

        private fun payload(): String = if (staleFirst && reads == 0) {
            "${"0".repeat(32)}\nISO14443A\nFFFFFFFF\n"
        } else {
            "$token\n$reply"
        }
    }
}
