package dev.flipper.internal.rpc

import com.flipperdevices.protobuf.FlipperProto.CommandStatus
import com.flipperdevices.protobuf.FlipperProto.Empty
import com.flipperdevices.protobuf.FlipperProto.Main
import com.flipperdevices.protobuf.app.AppProto
import com.flipperdevices.protobuf.storage.StorageProto
import com.google.protobuf.ByteString
import dev.flipper.api.model.FlipperRpcException
import dev.flipper.internal.io.ScanReportStorageException
import dev.flipper.internal.io.saveScanReport
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RfidScanTest {
    @get:Rule val appStorage = TemporaryFolder()
    private val scanner = TagScanner.RFID
    private val tag = "Key type: Test RFID\nData: 00010203A0FF00\n"
    private val staleId = "0".repeat(32)

    @Test fun savesOnlyTheMatchingReportWithAllDataBeforeDelete() = runBlocking {
        val device = ScannerDevice(tag, staleRead = "$staleId\n$tag")
        val saved = device.scan { id, bytes ->
            assertEquals(device.requestId, id)
            assertTrue(device.deletions.isEmpty())
            saveScanReport(appStorage.root, scanner.storageDirectory, id, bytes)
        }

        assertTrue(saved)
        assertEquals(listOf(scanner.reportPath), device.deletions)
        val files = File(appStorage.root, "rfid-scans").listFiles().orEmpty()
        assertEquals("${device.requestId}.txt", files.single().name)
        assertEquals("${device.requestId}\n$tag", files.single().readText())
    }

    @Test fun savesNativeRfidMetadataButDeletesOnlyTheTransientReport() = runBlocking {
        val device = ScannerDevice(tag + "Time: 1797465600\nRead: FULL\nSaved: /ext/lfrfid/Scan_{id}.rfid\n")
        assertTrue(device.scan(save = ::save))
        val report = File(appStorage.root, scanner.storageDirectory).listFiles().orEmpty().single().readText()
        assertTrue(report.contains("Data: 00010203A0FF00\n"))
        assertTrue(report.endsWith("Scan_${device.requestId}.rfid\n"))
        assertEquals(listOf(scanner.reportPath), device.deletions)
    }

    @Test fun sdFailurePreservesReportWithoutClaimingCardWasSaved() = runBlocking {
        val device = ScannerDevice(tag + "Time: 1797465600\nRead: FULL\nSaved: FAILED\n")
        val failure = runCatching { device.scan(save = ::save) }.exceptionOrNull()
        assertTrue(failure is CardSaveException)
        assertTrue(File(appStorage.root, scanner.storageDirectory).listFiles().orEmpty().single().exists())
        assertEquals(listOf(scanner.reportPath), device.deletions)
    }

    @Test fun noTagConsumesOnlyTheCurrentTimeoutMarker() = runBlocking {
        val device = ScannerDevice("TIMEOUT\n", staleRead = "$staleId\nTIMEOUT\n")
        assertFalse(device.scan { _, _ -> error("A timeout has no tag data to save") })
        assertEquals(listOf(scanner.timeoutPath), device.deletions)
    }

    @Test fun reportsRecoveryEvenWhenTheNewScanFindsNoTag() = runBlocking {
        val device = ScannerDevice(tag)
        val directory = File(appStorage.root, scanner.storageDirectory)
        directory.writeText("Block directory creation")
        var recoveredCount = 0
        val onReportRecovered: () -> Unit = { recoveredCount++ }
        assertTrue(
            runCatching { device.scan(onReportRecovered, ::save) }.exceptionOrNull() is ScanReportStorageException
        )
        val firstRequest = device.requestId
        assertEquals(0, recoveredCount)
        assertTrue(device.deletions.isEmpty())
        assertTrue(directory.delete())

        device.reply = "TIMEOUT\n"
        val newTagSaved = device.scan(onReportRecovered = {
            assertEquals(1, device.starts)
            assertTrue(device.deletions.isEmpty())
            assertEquals("$firstRequest\n$tag", File(directory, "$firstRequest.txt").readText())
            onReportRecovered()
        }) { id, bytes ->
            assertEquals(firstRequest, id)
            save(id, bytes)
        }

        assertFalse(newTagSaved)
        assertEquals(1, recoveredCount)
        assertEquals(2, device.starts)
        assertEquals("$firstRequest.txt", directory.listFiles().orEmpty().single().name)
        assertEquals(listOf(scanner.reportPath, scanner.timeoutPath), device.deletions)
    }

    @Test fun failedRemoteCleanupIsRetriedBeforeNewScan() = runBlocking {
        val device = ScannerDevice(tag)
        device.failDeletes = true
        assertTrue(device.scan(save = ::save))
        val firstRequest = device.requestId
        assertTrue(runCatching { device.scan(save = ::save) }.exceptionOrNull() is FlipperRpcException)
        assertEquals(1, device.starts)

        device.failDeletes = false
        assertTrue(device.scan(save = ::save))
        assertEquals(2, device.starts)
        assertEquals("$firstRequest\n$tag",
            File(appStorage.root, "rfid-scans/$firstRequest.txt").readText())
        assertEquals(2, File(appStorage.root, "rfid-scans").listFiles().orEmpty().size)
    }

    @Test fun malformedTagDataIsNeitherSavedNorDeleted() = runBlocking {
        val device = ScannerDevice("Key type: Test RFID\nData: 001\n")
        var savedRequest: String? = null
        val error = runCatching { device.scan { id, _ -> savedRequest = id } }.exceptionOrNull()
        assertEquals(FlipperRpcException.Reason.UNEXPECTED_RESPONSE, (error as FlipperRpcException).reason)
        assertNull(savedRequest)
        assertTrue(device.deletions.isEmpty())
    }

    private suspend fun save(id: String, bytes: ByteArray) =
        saveScanReport(appStorage.root, scanner.storageDirectory, id, bytes)

    private class ScannerDevice(var reply: String, private var staleRead: String? = null) {
        private val scanner = TagScanner.RFID
        private var commandId = 0
        private val client = RpcClient { ++commandId }
        private val files = mutableMapOf<String, String>()
        private var running = false
        var requestId = ""
            private set
        var starts = 0
            private set
        val deletions = mutableListOf<String>()
        var failDeletes = false

        suspend fun scan(
            onReportRecovered: () -> Unit = {},
            save: suspend (String, ByteArray) -> Unit,
        ): Boolean = client.scanRfid(save, onReportRecovered) { request ->
            val response = Main.newBuilder().setCommandId(request.commandId).setCommandStatus(CommandStatus.OK)
            when {
                request.hasAppLockStatusRequest() -> {
                    response.setAppLockStatusResponse(AppProto.LockStatusResponse.newBuilder().setLocked(running))
                    running = false
                }
                request.hasAppStartRequest() -> {
                    assertEquals("/ext/apps/RFID/rfid_scan.fap", request.appStartRequest.name)
                    assertFalse(files.containsKey(scanner.reportPath))
                    starts++
                    requestId = request.appStartRequest.args
                    assertTrue(requestId.matches(Regex("[0-9a-f]{32}")))
                    val path = if (reply == "TIMEOUT\n") scanner.timeoutPath else scanner.reportPath
                    files[path] = "$requestId\n$reply".replace("{id}", requestId)
                    running = true
                    response.setEmpty(Empty.getDefaultInstance())
                }
                request.hasStorageStatRequest() -> {
                    assertFalse(running)
                    val path = request.storageStatRequest.path
                    val size = if (path == scanner.appPath) 100 else files[path]?.length
                    if (size == null) response.setCommandStatus(CommandStatus.ERROR_STORAGE_NOT_EXIST)
                    else response.setStorageStatResponse(
                        StorageProto.StatResponse.newBuilder().setFile(StorageProto.File.newBuilder().setSize(size))
                    )
                }
                request.hasStorageReadRequest() -> {
                    val path = request.storageReadRequest.path
                    val payload = staleRead ?: files.getValue(path)
                    staleRead = null
                    response.setStorageReadResponse(StorageProto.ReadResponse.newBuilder()
                        .setFile(StorageProto.File.newBuilder().setData(ByteString.copyFromUtf8(payload))))
                }
                request.hasStorageDeleteRequest() -> {
                    val path = request.storageDeleteRequest.path
                    if (failDeletes) {
                        response.setCommandStatus(CommandStatus.ERROR_STORAGE_DENIED)
                    } else {
                        checkNotNull(files.remove(path))
                        deletions += path
                        response.setEmpty(Empty.getDefaultInstance())
                    }
                }
                else -> error("Unexpected request ${request.contentCase}")
            }
            client.onMessage(response.build())
            null
        }
    }
}
