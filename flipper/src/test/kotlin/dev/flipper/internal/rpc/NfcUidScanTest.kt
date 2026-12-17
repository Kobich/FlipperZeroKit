package dev.flipper.internal.rpc

import com.flipperdevices.protobuf.app.AppProto
import com.flipperdevices.protobuf.FlipperProto.CommandStatus
import com.flipperdevices.protobuf.FlipperProto.Empty
import com.flipperdevices.protobuf.FlipperProto.Main
import com.flipperdevices.protobuf.storage.StorageProto
import com.google.protobuf.ByteString
import dev.flipper.api.model.FlipperRpcException
import dev.flipper.api.model.NfcTagId
import dev.flipper.internal.io.saveScanReport
import java.io.File
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NfcUidScanTest {
    @get:Rule val appStorage = TemporaryFolder()

    @Test fun savesOnlyCurrentReportAndPreservesLeadingZeroes() = runBlocking {
        val device = ScannerDevice(reply = "ISO14443A\n003412AB\n", staleFirst = true)
        val tag = device.scan { id, bytes ->
            assertFalse(device.deleted)
            saveScanReport(appStorage.root, TagScanner.NFC.storageDirectory, id, bytes)
        }
        assertEquals(NfcTagId(NfcTagId.Technology.ISO14443A, "003412AB"), tag)
        val files = File(appStorage.root, "nfc-scans").listFiles().orEmpty()
        assertEquals(1, files.size)
        assertEquals("${device.token}\nISO14443A\n003412AB\n", files.single().readText())
        assertEquals(2, device.reads)
        assertTrue(device.deleted)
    }

    @Test fun nativeCardReportPreservesMetadataAndLeadingZeroes() = runBlocking {
        val device = ScannerDevice(reply = "ISO14443A\n003412AB\nProtocol: NTAG/Ultralight\n" +
            "ATQA: 0044\nSAK: 00\nTime: 1797465600\nRead: PARTIAL\nSaved: /ext/nfc/Scan_{id}.nfc\n")
        val tag = device.scan { id, bytes ->
            assertTrue(bytes.decodeToString().endsWith("Saved: /ext/nfc/Scan_$id.nfc\n"))
        }
        assertEquals("003412AB", tag?.uidHex)
        assertTrue(device.deleted)
    }

    @Test fun waitsForScannerToExitBeforeCheckingItsReport() = runBlocking {
        val device = ScannerDevice(reply = "ISO14443A\n003412AB\n", reportVisibleWhileRunning = true)

        assertEquals(NfcTagId(NfcTagId.Technology.ISO14443A, "003412AB"), device.scan())
        assertEquals(1, device.reads)
    }

    @Test fun explicitNoTagDiffersFromMalformedResult() = runBlocking {
        val noTag = ScannerDevice(reply = "TIMEOUT\n")
        assertNull(noTag.scan { _, _ -> error("A timeout should not be archived") })
        assertTrue(noTag.deleted)

        val malformed = ScannerDevice(reply = "ISO15693\n003412AB\n")
        val error = runCatching { malformed.scan() }.exceptionOrNull() as FlipperRpcException
        assertEquals(FlipperRpcException.Reason.UNEXPECTED_RESPONSE, error.reason)
        assertFalse(malformed.deleted)
    }

    @Test fun failedSaveLeavesReportForImportBeforeNextScan() = runBlocking {
        val device = ScannerDevice(reply = "ISO14443B\n10203040\n")
        val failure = IOException("App storage full")
        assertEquals(failure, runCatching { device.scan { _, _ -> throw failure } }.exceptionOrNull())
        val firstRequest = device.token
        assertFalse(device.deleted)

        val imported = mutableListOf<String>()
        var recovered = false
        device.scan(onReportRecovered = {
            assertEquals(listOf(firstRequest), imported)
            assertEquals(firstRequest, device.token)
            recovered = true
        }) { id, _ ->
            assertFalse(device.deleted)
            assertEquals(id, device.token)
            imported += id
        }
        assertTrue(recovered)
        assertEquals(listOf(firstRequest, device.token), imported)
        assertTrue(device.deleted)
    }

    private class ScannerDevice(
        private val reply: String,
        private val staleFirst: Boolean = false,
        private val reportVisibleWhileRunning: Boolean = false,
    ) {
        private var commandId = 0
        private val client = RpcClient { ++commandId }
        private var hasResult = false
        private var lockPollsUntilExit = 0
        var token = ""
            private set
        var reads = 0
            private set
        var deleted = false
            private set

        suspend fun scan(
            onReportRecovered: () -> Unit = {},
            save: suspend (String, ByteArray) -> Unit = { _, _ -> },
        ) = client.scanNfcUid(save, onReportRecovered) { request ->
            val response = Main.newBuilder().setCommandId(request.commandId).setCommandStatus(CommandStatus.OK)
            when {
                request.hasStorageStatRequest() -> {
                    assertEquals("Storage.Stat while the scanner is still writing", 0, lockPollsUntilExit)
                    when {
                        request.storageStatRequest.path == TagScanner.NFC.appPath -> response.setStorageStatResponse(
                            StorageProto.StatResponse.newBuilder().setFile(StorageProto.File.newBuilder().setSize(100)))
                        hasResult -> response.setStorageStatResponse(StorageProto.StatResponse.newBuilder()
                            .setFile(StorageProto.File.newBuilder().setSize(payload().length)))
                        else -> response.setCommandStatus(CommandStatus.ERROR_STORAGE_NOT_EXIST)
                    }
                }
                request.hasAppLockStatusRequest() -> {
                    if (lockPollsUntilExit > 0) lockPollsUntilExit--
                    response.setAppLockStatusResponse(
                        AppProto.LockStatusResponse.newBuilder().setLocked(lockPollsUntilExit > 0)
                    )
                }
                request.hasAppStartRequest() -> {
                    assertEquals(TagScanner.NFC.appPath, request.appStartRequest.name)
                    token = request.appStartRequest.args
                    hasResult = true
                    if (reportVisibleWhileRunning) lockPollsUntilExit = 2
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
                    hasResult = false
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
            "$token\n$reply".replace("{id}", token)
        }
    }
}
