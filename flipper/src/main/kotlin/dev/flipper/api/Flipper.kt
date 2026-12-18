package dev.flipper.api

import android.content.Context
import dev.flipper.api.model.DeviceScanResult
import dev.flipper.api.model.SavedTagKind
import dev.flipper.api.model.SavedTags
import dev.flipper.api.model.PendingFileCleanup
import dev.flipper.api.model.PowerInfo
import dev.flipper.api.model.StorageEntry
import dev.flipper.api.model.StorageInfo
import dev.flipper.api.model.TransferProgress
import dev.flipper.api.model.TransferResult
import java.io.InputStream
import java.io.OutputStream
import com.flipperdevices.protobuf.FlipperProto
import dev.flipper.api.model.BleConnectionState
import dev.flipper.api.model.BleDevice
import dev.flipper.api.model.KnownDevicesResult
import dev.flipper.api.model.NfcTagId
import dev.flipper.api.model.DeviceInfo
import dev.flipper.api.model.FlipperRpcException
import dev.flipper.api.model.BleFailure
import dev.flipper.api.model.RpcStatus
import dev.flipper.internal.DefaultFlipper
import dev.flipper.internal.permissions.BluetoothPermissionChecker
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

interface Flipper {
    /** On demand only. Force a fresh directory and checksum comparison even if the storage timestamp matches. */
    suspend fun savedTags(kind: SavedTagKind, forceRefresh: Boolean = false): SavedTags? =
        throw UnsupportedOperationException("Saved tags are unavailable")

    /** ACTIVE indicates that the current GATT session returned a valid PingResponse. */
    val rpcStatus: StateFlow<RpcStatus>
    val connection: StateFlow<BleConnectionState>
    val discoveredDevices: StateFlow<List<BleDevice>>
    val isScanning: StateFlow<Boolean>
    val isRecovering: StateFlow<Boolean>
    val pendingFileCleanup: StateFlow<List<PendingFileCleanup>>
    suspend fun cleanupPendingFiles()

    /** No replay; a slow observer may lose old messages. Typed requests use a separate internal router. */
    val messages: SharedFlow<FlipperProto.Main>
    fun nextCommandId(): Int
    /** A successful send acknowledges GATT writes; the caller must await and validate the RPC reply. */
    suspend fun sendMessage(message: FlipperProto.Main): BleFailure?

    /** Requires Connected + RPC ACTIVE. Collects the whole reply; cancellation never returns partial data.
     * @throws FlipperRpcException on timeout, session loss, transport/protocol failure or an RPC error.
     */
    suspend fun getDeviceInfo(timeoutMillis: Long = 10_000L): DeviceInfo

    suspend fun getPowerInfo(timeoutMillis: Long = 10_000L): PowerInfo

    /** Scanner FAP v3+. Saves on Flipper only. Never transfers tag contents or reports. */
    suspend fun scanOnFlipper(kind: SavedTagKind): DeviceScanResult =
        throw UnsupportedOperationException("This Flipper client does not support local scans")

    /** Reads one tag on the connected Flipper and saves its report in private app storage.
     * Null means the scanner found no tag.
     * Requires the NFC UID Scan FAP on the Flipper's SD card.
     */
    suspend fun scanNfcUid(): NfcTagId? =
        throw UnsupportedOperationException("This Flipper client does not support NFC UID scanning")

    /** Reports when a previous scan is available in app storage before starting the new scan. */
    suspend fun scanNfcUid(onReportRecovered: () -> Unit): NfcTagId? = scanNfcUid()

    /**
     * Reads one 125 kHz RFID tag and saves its report in private app storage.
     * Returns true after the report is saved, or false if no tag was found.
     * Requires the RFID Scan FAP on the Flipper's SD card.
     */
    suspend fun scanRfid(): Boolean =
        throw UnsupportedOperationException("This Flipper client does not support RFID scanning")

    /** Reports when a previous scan is available in app storage before starting the new scan. */
    suspend fun scanRfid(onReportRecovered: () -> Unit): Boolean = scanRfid()
    /** Reads capacity for a storage path such as /ext. Requires an active RPC session. */
    suspend fun getStorageInfo(path: String, timeoutMillis: Long = 10_000L): StorageInfo =
        throw UnsupportedOperationException("This Flipper client does not report storage capacity")
    /** Completes only after PingResponse, rather than GATT write acknowledgement. */
    suspend fun ping(timeoutMillis: Long = 10_000L)
    suspend fun listFiles(path: String, timeoutMillis: Long = 30_000L, expectedDeviceAddress: String? = null): List<StorageEntry>

    /**
     * Permanently deletes one file by absolute ASCII path and waits for the Flipper's reply.
     * Only verified uploads from this installation may be deleted. Device UID, path, size and MD5 must match.
     * Pass the address used to list the file to prevent deletion after a device switch.
     */
    suspend fun deleteFile(path: String, expectedDeviceAddress: String? = null, expectedSizeBytes: Long? = null): Unit =
        throw UnsupportedOperationException("This Flipper client does not support deleting files")

    /** Streams on IO; the caller owns/ closes the stream. Success includes size and MD5 verification.
     * Cancellation/failure during transfer disconnects this session; a partial destination may remain.
     * timeoutMillis=0 has no total duration limit; stalled streaming exchanges still fail after 60s.
     */
    suspend fun downloadFile(path: String, destination: OutputStream,
        timeoutMillis: Long = 0L, expectedDeviceAddress: String? = null, onProgress: (TransferProgress) -> Unit = {}): TransferResult

    /** Experimental. External writers to the same destination are unsupported: firmware Rename is not no-replace.
     * Chooses a free name: file.ext, file (2).ext, etc. Writes through an owned temporary file.
     * ASCII absolute paths only. The caller owns/closes source. One storage operation at a time.
     * Failed/cancelled UUID temp uploads are deleted; offline cleanup is persisted.
     * An ambiguous final destination is left for inspection, never auto-deleted.
     * expectedDeviceAddress is checked after acquiring the storage lock.
     */
    suspend fun uploadFile(path: String, source: InputStream, sizeBytes: Long? = null,
        timeoutMillis: Long = 0L, expectedDeviceAddress: String? = null, onProgress: (TransferProgress) -> Unit = {}): TransferResult

    /** Saved BLE/dual/unknown-type devices plus currently connected system GATT devices.
     * Requires connectPermissions, never scan/location permission; no connection state is changed.
     * Connection/RPC readiness must still be established with connect(device).
     */
    suspend fun getKnownDevices(): KnownDevicesResult

    suspend fun startScan()
    suspend fun stopScan()
    suspend fun connect(device: BleDevice)
    suspend fun disconnect()
    /** Permanently releases this client. Create a new instance after closing. */
    suspend fun close()

    companion object {
        /** The host owns permission requests and must close the client when its lifetime ends. */
        fun create(context: Context): Flipper {
            val applicationContext = context.applicationContext
            return DefaultFlipper(applicationContext, BluetoothPermissionChecker(applicationContext))
        }
    }
}
