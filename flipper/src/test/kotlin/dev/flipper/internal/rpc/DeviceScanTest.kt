package dev.flipper.internal.rpc

import com.flipperdevices.protobuf.FlipperProto.CommandStatus
import com.flipperdevices.protobuf.FlipperProto.Empty
import com.flipperdevices.protobuf.FlipperProto.Main
import com.flipperdevices.protobuf.app.AppProto
import com.flipperdevices.protobuf.storage.StorageProto
import dev.flipper.api.model.DeviceScanResult
import dev.flipper.api.model.FlipperRpcException
import dev.flipper.api.model.SavedTagKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceScanTest {
    @Test fun nfcOnlyChecksMetadata() = runBlocking {
        assertEquals(DeviceScanResult.SAVED, scan(SavedTagKind.NFC))
    }

    @Test fun rfidOnlyChecksMetadata() = runBlocking {
        assertEquals(DeviceScanResult.SAVED, scan(SavedTagKind.RFID))
    }

    @Test fun incompleteNfcIsReportedSeparately() = runBlocking {
        assertEquals(DeviceScanResult.LIMITED, scan(SavedTagKind.NFC, partial = true))
    }

    @Test fun missingOrEmptyFileIsNotSuccess() = runBlocking {
        assertEquals(DeviceScanResult.NOT_SAVED, scan(SavedTagKind.NFC, size = null))
        assertEquals(DeviceScanResult.NOT_SAVED, scan(SavedTagKind.RFID, size = 0))
    }

    @Test fun busyDeviceCannotStartScanner() = runBlocking {
        val error = runCatching { scan(SavedTagKind.NFC, busy = true) }.exceptionOrNull()
        assertEquals(CommandStatus.ERROR_APP_SYSTEM_LOCKED_VALUE, (error as FlipperRpcException).statusCode)
    }

    private suspend fun scan(
        kind: SavedTagKind,
        partial: Boolean = false,
        size: Int? = 80,
        busy: Boolean = false,
    ): DeviceScanResult {
        var sequence = 0
        val client = RpcClient { ++sequence }
        val nfc = kind == SavedTagKind.NFC
        val app = if (nfc) "/ext/apps/NFC/nfc_uid_scan.fap" else "/ext/apps/RFID/rfid_scan.fap"
        var id: String? = null
        var finished = false
        return client.scanOnFlipper(kind) { request ->
            val response = Main.newBuilder().setCommandId(request.commandId).setCommandStatus(CommandStatus.OK)
            when {
                request.hasAppLockStatusRequest() -> {
                    response.setAppLockStatusResponse(AppProto.LockStatusResponse.newBuilder().setLocked(busy))
                    finished = id != null
                }
                request.hasAppStartRequest() -> {
                    check(!busy && id == null)
                    assertEquals(app, request.appStartRequest.name)
                    val args = request.appStartRequest.args
                    assertTrue(args.matches(Regex("local:[0-9a-f]{32}")))
                    id = args.substringAfter(':')
                    response.setEmpty(Empty.getDefaultInstance())
                }
                request.hasStorageStatRequest() -> {
                    val path = request.storageStatRequest.path
                    val length = when {
                        id == null && path == app -> 100
                        finished && nfc && path == "/ext/nfc/Scan_$id.nfc" -> if (partial) null else size
                        finished && nfc && path == "/ext/nfc/Partial_$id.nfc" -> if (partial) size else null
                        finished && !nfc && path == "/ext/lfrfid/Scan_$id.rfid" -> size
                        else -> error("Unexpected stat: $path")
                    }
                    if (length == null) response.setCommandStatus(CommandStatus.ERROR_STORAGE_NOT_EXIST)
                    else response.setStorageStatResponse(
                        StorageProto.StatResponse.newBuilder().setFile(StorageProto.File.newBuilder().setSize(length))
                    )
                }
                else -> error("Unexpected RPC: ${request.contentCase}")
            }
            client.onMessage(response.build())
            null
        }
    }
}
