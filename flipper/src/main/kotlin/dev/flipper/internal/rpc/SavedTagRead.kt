package dev.flipper.internal.rpc

import com.flipperdevices.protobuf.FlipperProto
import dev.flipper.api.model.BleFailure
import dev.flipper.api.model.SavedTagKind
import dev.flipper.api.model.StorageEntry
import dev.flipper.internal.tags.IndexedTag
import dev.flipper.internal.tags.parseSavedTag
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The index bounds the listed size before allocation. Drain even a growing file. */
internal suspend fun RpcClient.readSavedTag(
    kind: SavedTagKind,
    path: String,
    entry: StorageEntry,
    send: suspend (FlipperProto.Main) -> BleFailure?,
    onDrained: () -> Unit,
): IndexedTag? {
    val bytes = ByteArray(entry.sizeBytes.toInt())
    val digest = MessageDigest.getInstance("MD5")
    var received = 0L
    readFile(path, 0L, send, onCanceledReadDrained = onDrained) { chunk ->
        if (received + chunk.size <= entry.sizeBytes) {
            chunk.copyInto(bytes, received.toInt())
            digest.update(chunk)
        }
        received += chunk.size
    }
    onDrained()
    if (received != entry.sizeBytes) throw IOException("Tag size changed during read")
    val expected = entry.md5 ?: md5(path, finalizationTimeout(entry.sizeBytes), send)
    return withContext(Dispatchers.Default) {
        val actual = digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
        if (actual != expected) throw IOException("Tag checksum changed during read")
        parseSavedTag(kind, path, bytes.toString(Charsets.UTF_8))?.let { IndexedTag(it, received, actual) }
    }
}
