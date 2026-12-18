package dev.flipper.internal.rpc

import com.flipperdevices.protobuf.FlipperProto.Main
import com.flipperdevices.protobuf.storage.StorageProto
import com.google.protobuf.ByteString
import dev.flipper.api.model.BleFailure
import dev.flipper.api.model.SavedTagKind.NFC
import dev.flipper.internal.tags.SavedTagIndex
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SavedTagReadTest {
    private var id = 0
    private val client = RpcClient { ++id }
    private var now = 0L
    private val index = SavedTagIndex { now }
    private val data = "Filetype: Flipper NFC device\nDevice type: UID\nUID: 01 02"
    private val md5 = MessageDigest.getInstance("MD5").digest(data.toByteArray()).joinToString("") { "%02x".format(it) }
    private var payload = data
    private var includeHash = true
    private val calls = mutableListOf<String>()

    private val send: suspend (Main) -> BleFailure? = { request ->
        val response = Main.newBuilder().setCommandId(request.commandId)
        when {
            request.hasStorageTimestampRequest() -> {
                calls += "stamp"
                response.setStorageTimestampResponse(StorageProto.TimestampResponse.newBuilder().setTimestamp(7))
            }
            request.hasStorageListRequest() -> {
                calls += "list"
                assertEquals("/ext/nfc", request.storageListRequest.path)
                assertTrue(request.storageListRequest.includeMd5)
                val list = StorageProto.ListResponse.newBuilder()
                    .addFile(StorageProto.File.newBuilder().setName("assets").setType(StorageProto.File.FileType.DIR))
                for (name in listOf("a.nfc", "b.nfc")) {
                    list.addFile(StorageProto.File.newBuilder().setName(name).setSize(data.length)
                        .setMd5Sum(if (includeHash) md5 else ""))
                }
                response.setStorageListResponse(list)
            }
            request.hasStorageReadRequest() -> {
                calls += "read"
                fun part(value: String) = StorageProto.ReadResponse.newBuilder()
                    .setFile(StorageProto.File.newBuilder().setData(ByteString.copyFromUtf8(value)))
                client.onMessage(response.setHasNext(true).setStorageReadResponse(part(payload.take(10))).build())
                response.setHasNext(false).setStorageReadResponse(part(payload.drop(10)))
            }
            request.hasStorageMd5SumRequest() -> {
                calls += "md5"
                response.setStorageMd5SumResponse(StorageProto.Md5sumResponse.newBuilder().setMd5Sum(md5))
            }
            else -> error("Unexpected RPC ${request.contentCase}")
        }
        client.onMessage(response.build())
        null
    }

    private suspend fun read(force: Boolean = false) = index.read(NFC, force, now,
        timestamp = { client.storageTimestamp(send) },
        list = { client.listFiles(it, 1000, true, send) },
        download = { path, entry -> client.readSavedTag(NFC, path, entry, send) {} })

    @Test fun twoTagsCostFiveColdCallsOneWarmAndThreeForced() = runBlocking {
        val tags = read()
        assertTrue(tags.complete)
        assertEquals(2, tags.tags.size)
        assertEquals(listOf("stamp", "list", "read", "read", "stamp"), calls)
        calls.clear()
        now += 60_000
        assertEquals(tags, read())
        assertEquals(listOf("stamp"), calls)
        calls.clear()
        assertEquals(tags, read(force = true))
        assertEquals(listOf("stamp", "list", "stamp"), calls)
    }

    @Test fun changedContentAndSizeNeverValidateTheCache() = runBlocking {
        for (invalid in listOf(data.dropLast(1), data + " ", data.replace("02", "03"))) {
            payload = invalid
            val result = read()
            assertFalse(result.complete)
            assertTrue(result.tags.isEmpty())
        }
        payload = data
        assertEquals(2, read().tags.size)
    }

    @Test fun missingListingDigestFallsBackToDeviceVerification() = runBlocking {
        includeHash = false
        assertTrue(read().complete)
        assertEquals(2, calls.count { it == "md5" })
    }
}
