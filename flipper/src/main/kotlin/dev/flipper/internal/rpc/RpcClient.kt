package dev.flipper.internal.rpc

import com.flipperdevices.protobuf.FlipperProto
import com.flipperdevices.protobuf.app.AppProto
import com.flipperdevices.protobuf.storage.StorageProto
import com.flipperdevices.protobuf.system.SystemProto
import com.google.protobuf.ByteString
import dev.flipper.api.model.BleFailure
import dev.flipper.api.model.DeviceInfo
import dev.flipper.internal.io.UploadedFile
import dev.flipper.api.model.FlipperRpcException
import dev.flipper.api.model.FlipperRpcException.Reason
import dev.flipper.api.model.PowerInfo
import dev.flipper.api.model.StorageEntry
import dev.flipper.api.model.StorageInfo
import java.io.InputStream
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext

/** Router state is confined to the connection owner dispatcher (Main in DefaultFlipper). */
internal class RpcClient(private val idleTimeoutMillis: Long = 60_000L, private val nextCommandId: () -> Int) {
    private class Pending {
        // Bounded, lossless for accepted frames. Overflow fails the request explicitly.
        val messages = Channel<FlipperProto.Main>(128)
        val failure = CompletableDeferred<Nothing>()
        var activityNanos = System.nanoTime()

        suspend fun awaitMessage(): FlipperProto.Main = select {
            failure.onAwait { it }
            messages.onReceive { it }
        }
    }
    private val pending = mutableMapOf<Int, Pending>()

    private suspend fun exchange(
        timeoutMillis: Long,
        send: suspend (Int) -> Unit,
        allowIdle: Boolean = false,
        onCanceledReadDrained: (() -> Unit)? = null,
        receive: suspend (FlipperProto.Main) -> Unit,
    ) {
        require(timeoutMillis >= 0) { "timeoutMillis must be positive" }
        val id = nextCommandId()
        val response = Pending()
        check(id !in pending) { "Duplicate command ID" }
        pending[id] = response
        var requestSent = false
        var lastMessage: FlipperProto.Main? = null
        try {
            val operation: suspend () -> Unit = {
                coroutineScope {
                    val sender = launch(start = CoroutineStart.UNDISPATCHED) {
                        try {
                            send(id)
                            requestSent = true
                        }
                        catch (cancel: CancellationException) { response.failure.completeExceptionally(cancel); throw cancel }
                    }
                    val watchdog = if (timeoutMillis == 0L && !allowIdle) launch {
                        while (isActive) {
                            delay(minOf(1_000L, idleTimeoutMillis))
                            if ((System.nanoTime() - response.activityNanos) / 1_000_000 >= idleTimeoutMillis) {
                                throw FlipperRpcException(Reason.TIMEOUT,
                                    "RPC made no progress for $idleTimeoutMillis ms", commandId = id)
                            }
                        }
                    } else null
                    try {
                        do {
                            val message = response.awaitMessage()
                            lastMessage = message
                            receive(message)
                        } while (message.hasNext)
                        sender.join() // Fast replies must still wait for the GATT write acknowledgement.
                    } finally { watchdog?.cancel() }
                }
            }
            if (timeoutMillis == 0L) operation()
            else if (withTimeoutOrNull(timeoutMillis) { operation(); true } == null) {
                throw FlipperRpcException(Reason.TIMEOUT, "RPC timed out after $timeoutMillis ms", commandId = id)
            }
        } catch (cancel: CancellationException) {
            val last = lastMessage
            if (onCanceledReadDrained != null && (requestSent || last != null) && drainCanceledRead(response, last)) {
                onCanceledReadDrained()
            }
            throw cancel
        } finally {
            if (pending[id] === response) pending.remove(id)
            response.messages.cancel()
            response.failure.cancel()
        }
    }

    private suspend fun drainCanceledRead(response: Pending, last: FlipperProto.Main?): Boolean = withContext(NonCancellable) {
        try {
            withTimeoutOrNull(5_000L) {
                var message = last ?: response.awaitMessage()
                while (message.hasStorageReadResponse() && message.hasNext) message = response.awaitMessage()
                message.hasStorageReadResponse()
            } == true
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun sendChecked(message: FlipperProto.Main, send: suspend (FlipperProto.Main) -> BleFailure?) {
        send(message)?.let { failure ->
            throw FlipperRpcException(Reason.SEND_FAILED, "RPC send failed: $failure",
                commandId = message.commandId, transportFailure = failure)
        }
        pending[message.commandId]?.activityNanos = System.nanoTime()
    }

    private fun expect(message: FlipperProto.Main, valid: Boolean) {
        if (!valid) throw FlipperRpcException(Reason.UNEXPECTED_RESPONSE,
            "Unexpected RPC response: "+message.contentCase, commandId = message.commandId)
    }

    private suspend fun fields(
        power: Boolean, timeoutMillis: Long, send: suspend (FlipperProto.Main) -> BleFailure?,
    ): Map<String, String> {
        require(timeoutMillis > 0)
        val fields = linkedMapOf<String, String>()
        exchange(timeoutMillis, { id ->
            val request = FlipperProto.Main.newBuilder().setCommandId(id)
            if (power) request.setSystemPowerInfoRequest(SystemProto.PowerInfoRequest.getDefaultInstance())
            else request.setSystemDeviceInfoRequest(SystemProto.DeviceInfoRequest.getDefaultInstance())
            sendChecked(request.build(), send)
        }) { message ->
            expect(message, if (power) message.hasSystemPowerInfoResponse() else message.hasSystemDeviceInfoResponse())
            val (key, value) = if (power) message.systemPowerInfoResponse.let { it.key to it.value }
                else message.systemDeviceInfoResponse.let { it.key to it.value }
            expect(message, key.isNotBlank())
            fields[key] = value
        }
        return fields.toMap()
    }

    suspend fun getDeviceInfo(timeoutMillis: Long, send: suspend (FlipperProto.Main) -> BleFailure?): DeviceInfo =
        DeviceInfo(fields(false, timeoutMillis, send))

    suspend fun getPowerInfo(timeoutMillis: Long, send: suspend (FlipperProto.Main) -> BleFailure?): PowerInfo =
        PowerInfo(fields(true, timeoutMillis, send))

    suspend fun getStorageInfo(path: String, timeoutMillis: Long, send: suspend (FlipperProto.Main) -> BleFailure?): StorageInfo {
        var result: StorageInfo? = null
        exchange(timeoutMillis, { id ->
            sendChecked(FlipperProto.Main.newBuilder().setCommandId(id)
                .setStorageInfoRequest(StorageProto.InfoRequest.newBuilder().setPath(path)).build(), send)
        }) { message ->
            expect(message, message.hasStorageInfoResponse() && !message.hasNext)
            val capacity = message.storageInfoResponse
            expect(message, capacity.freeSpace >= 0 && capacity.freeSpace <= capacity.totalSpace)
            result = StorageInfo(capacity.totalSpace, capacity.freeSpace)
        }
        return checkNotNull(result)
    }

    suspend fun ping(timeoutMillis: Long, send: suspend (FlipperProto.Main) -> BleFailure?) {
        require(timeoutMillis > 0)
        exchange(timeoutMillis, { id -> sendChecked(FlipperProto.Main.newBuilder().setCommandId(id)
            .setSystemPingRequest(SystemProto.PingRequest.getDefaultInstance()).build(), send)
        }) { expect(it, it.hasSystemPingResponse() && !it.hasNext) }
    }

    suspend fun startApp(path: String, args: String, timeoutMillis: Long, send: suspend (FlipperProto.Main) -> BleFailure?) {
        exchange(timeoutMillis, { id ->
            sendChecked(FlipperProto.Main.newBuilder().setCommandId(id)
                .setAppStartRequest(AppProto.StartRequest.newBuilder().setName(path).setArgs(args)).build(), send)
        }) { expect(it, it.hasEmpty() && !it.hasNext) }
    }

    suspend fun isAppRunning(timeoutMillis: Long, send: suspend (FlipperProto.Main) -> BleFailure?): Boolean {
        var locked = false
        exchange(timeoutMillis, { id ->
            sendChecked(FlipperProto.Main.newBuilder().setCommandId(id)
                .setAppLockStatusRequest(AppProto.LockStatusRequest.getDefaultInstance()).build(), send)
        }) {
            expect(it, it.hasAppLockStatusResponse() && !it.hasNext)
            locked = it.appLockStatusResponse.locked
        }
        return locked
    }

    suspend fun storageTimestamp(send: suspend (FlipperProto.Main) -> BleFailure?): Long? {
        var stamp: Long? = null
        try {
            exchange(5_000L, { id ->
                sendChecked(FlipperProto.Main.newBuilder().setCommandId(id)
                    .setStorageTimestampRequest(StorageProto.TimestampRequest.newBuilder().setPath("/ext"))
                    .build(), send)
            }) { response ->
                expect(response, response.hasStorageTimestampResponse() && !response.hasNext)
                stamp = (response.storageTimestampResponse.timestamp.toLong() and 0xffffffffL).takeIf { it != 0L }
            }
        } catch (error: FlipperRpcException) {
            if (error.reason != Reason.REMOTE_ERROR ||
                error.statusCode !in setOf(FlipperProto.CommandStatus.ERROR_NOT_IMPLEMENTED_VALUE,
                    FlipperProto.CommandStatus.ERROR_STORAGE_NOT_IMPLEMENTED_VALUE)) throw error
        }
        return stamp
    }

    suspend fun listFiles(path: String, timeoutMillis: Long, includeMd5: Boolean = false, send: suspend (FlipperProto.Main) -> BleFailure?): List<StorageEntry> {
        val files = mutableListOf<StorageEntry>()
        exchange(timeoutMillis, { id -> sendChecked(FlipperProto.Main.newBuilder().setCommandId(id)
            .setStorageListRequest(StorageProto.ListRequest.newBuilder().setPath(path).setIncludeMd5(includeMd5)).build(), send)
        }) { message ->
            expect(message, message.hasStorageListResponse())
            message.storageListResponse.fileList.forEach { file ->
                expect(message, file.name.isNotBlank() && '/' !in file.name && file.name != "." && file.name != ".." &&
                    file.type != StorageProto.File.FileType.UNRECOGNIZED)
                files += StorageEntry(file.name, file.type == StorageProto.File.FileType.DIR,
                    file.size.toLong() and 0xffffffffL, md5 = file.md5Sum.lowercase().takeIf { includeMd5 && it.isNotBlank() })
            }
        }
        return files.sortedWith(compareByDescending<StorageEntry> { it.isDirectory }.thenBy { it.name.lowercase() })
    }

    suspend fun stat(path: String, timeoutMillis: Long, send: suspend (FlipperProto.Main) -> BleFailure?): StorageEntry {
        var result: StorageEntry? = null
        exchange(timeoutMillis, { id -> sendChecked(FlipperProto.Main.newBuilder().setCommandId(id)
            .setStorageStatRequest(StorageProto.StatRequest.newBuilder().setPath(path)).build(), send)
        }) { message ->
            expect(message, message.hasStorageStatResponse() && message.storageStatResponse.hasFile() && !message.hasNext)
            val file = message.storageStatResponse.file
            expect(message, file.type != StorageProto.File.FileType.UNRECOGNIZED)
            result = StorageEntry(file.name, file.type == StorageProto.File.FileType.DIR, file.size.toLong() and 0xffffffffL)
        }
        return checkNotNull(result)
    }

    suspend fun md5(path: String, timeoutMillis: Long, send: suspend (FlipperProto.Main) -> BleFailure?): String {
        var result = ""
        exchange(timeoutMillis, { id -> sendChecked(FlipperProto.Main.newBuilder().setCommandId(id)
            .setStorageMd5SumRequest(StorageProto.Md5sumRequest.newBuilder().setPath(path)).build(), send)
        }, allowIdle = timeoutMillis == 0L) { message ->
            expect(message, message.hasStorageMd5SumResponse() && !message.hasNext)
            result = message.storageMd5SumResponse.md5Sum.lowercase()
            expect(message, result.matches(Regex("[0-9a-f]{32}")))
        }
        return result
    }

    suspend fun readFile(path: String, timeoutMillis: Long, send: suspend (FlipperProto.Main) -> BleFailure?,
        onCanceledReadDrained: (() -> Unit)? = null,
        onChunk: suspend (ByteArray) -> Unit) {
        exchange(timeoutMillis, { id -> sendChecked(FlipperProto.Main.newBuilder().setCommandId(id)
            .setStorageReadRequest(StorageProto.ReadRequest.newBuilder().setPath(path)).build(), send)
        }, onCanceledReadDrained = onCanceledReadDrained) { message ->
            expect(message, message.hasStorageReadResponse() && message.storageReadResponse.hasFile())
            onChunk(message.storageReadResponse.file.data.toByteArray())
        }
    }

    suspend fun writeFile(path: String, source: InputStream, timeoutMillis: Long,
        send: suspend (FlipperProto.Main) -> BleFailure?, onChunk: (ByteArray) -> Unit) {
        var finalSent = false
        exchange(timeoutMillis, { id ->
            val buffer = ByteArray(512)
            while (true) {
                coroutineContext.ensureActive()
                val count = runInterruptible(Dispatchers.IO) { source.read(buffer) }
                if (count < 0) break
                if (count == 0) continue
                val data = buffer.copyOf(count)
                sendChecked(FlipperProto.Main.newBuilder().setCommandId(id).setHasNext(true)
                    .setStorageWriteRequest(StorageProto.WriteRequest.newBuilder().setPath(path)
                        .setFile(StorageProto.File.newBuilder().setData(ByteString.copyFrom(data)))).build(), send)
                onChunk(data)
            }
            // Empty final block also creates an empty file and terminates an exact 512-byte series.
            finalSent = true
            sendChecked(FlipperProto.Main.newBuilder().setCommandId(id).setHasNext(false)
                .setStorageWriteRequest(StorageProto.WriteRequest.newBuilder().setPath(path)
                    .setFile(StorageProto.File.getDefaultInstance())).build(), send)
        }) { message -> expect(message, finalSent && message.hasEmpty() && !message.hasNext) }
    }

    suspend fun deleteUploadedFile(
        path: String,
        expectedSizeBytes: Long?,
        uid: String,
        upload: UploadedFile?,
        revoke: suspend (UploadedFile) -> Unit,
        send: suspend (FlipperProto.Main) -> BleFailure?,
    ) {
        check(upload != null && upload.belongsTo(uid, path)) {
            "Only files uploaded by this app can be deleted."
        }
        val file = stat(path, 5_000L, send)
        check(!file.isDirectory && upload.size == file.sizeBytes &&
            (expectedSizeBytes == null || file.sizeBytes == expectedSizeBytes)) {
            "The file changed on Flipper. Refresh the folder and select it again."
        }
        check(upload.md5 == md5(path, finalizationTimeout(file.sizeBytes), send)) {
            "File contents changed. Deletion blocked."
        }
        // A disconnect after Delete can leave the outcome unknown. Fail closed on retry.
        revoke(upload)
        deleteFile(path, send)
    }

    suspend fun deleteFile(path: String, send: suspend (FlipperProto.Main) -> BleFailure?) {
        exchange(15_000, { id -> sendChecked(FlipperProto.Main.newBuilder().setCommandId(id)
            .setStorageDeleteRequest(StorageProto.DeleteRequest.newBuilder().setPath(path).setRecursive(false)).build(), send)
        }) { expect(it, it.hasEmpty() && !it.hasNext) }
    }

    suspend fun renameFile(from: String, to: String, timeoutMillis: Long = 120_000L, send: suspend (FlipperProto.Main) -> BleFailure?) {
        exchange(timeoutMillis, { id -> sendChecked(FlipperProto.Main.newBuilder().setCommandId(id)
            .setStorageRenameRequest(StorageProto.RenameRequest.newBuilder().setOldPath(from).setNewPath(to)).build(), send)
        }, allowIdle = true) { expect(it, it.hasEmpty() && !it.hasNext) }
    }

    fun onMessage(message: FlipperProto.Main) {
        val response = pending[message.commandId] ?: return
        response.activityNanos = System.nanoTime()
        if (message.commandStatusValue != FlipperProto.CommandStatus.OK_VALUE) {
            response.failure.completeExceptionally(FlipperRpcException(Reason.REMOTE_ERROR,
                "RPC status: "+message.commandStatus+" ("+message.commandStatusValue+")",
                commandId = message.commandId, statusCode = message.commandStatusValue))
        } else if (!response.messages.trySend(message).isSuccess) {
            response.failure.completeExceptionally(FlipperRpcException(Reason.UNEXPECTED_RESPONSE,
                "RPC response buffer overflow; destination is too slow", commandId = message.commandId))
        }
    }

    fun onSessionClosed() {
        val requests = pending.toMap()
        pending.clear()
        requests.forEach { (id, response) -> response.failure.completeExceptionally(
            FlipperRpcException(Reason.SESSION_CLOSED, "RPC session closed", commandId = id)) }
    }
}
