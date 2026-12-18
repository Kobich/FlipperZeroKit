package dev.flipper.internal.tags

import dev.flipper.api.model.FlipperRpcException
import dev.flipper.api.model.SavedTag
import dev.flipper.api.model.SavedTagKind
import dev.flipper.api.model.SavedTags
import dev.flipper.api.model.StorageEntry
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException

/** Owned by one RPC session. All calls are serialized by DefaultFlipper.storageMutex. */
internal class SavedTagIndex(private val now: () -> Long) {
    private data class Snapshot(
        val files: Map<String, IndexedTag>,
        val stamp: Long?,
        val reconciledAt: Long,
        val complete: Boolean,
    )

    private val snapshots = mutableMapOf<SavedTagKind, Snapshot>()
    private var lastProbe: Long? = null
    private var lastStamp: Long? = null

    /** Writes invalidate both directories because the timestamp belongs to the whole SD card. */
    fun invalidate() {
        lastProbe = null
        snapshots.entries.forEach { it.setValue(it.value.copy(stamp = null, complete = false)) }
    }

    suspend fun read(
        kind: SavedTagKind,
        force: Boolean,
        requestedAt: Long,
        timestamp: suspend () -> Long?,
        list: suspend (String) -> List<StorageEntry>,
        download: suspend (String, StorageEntry) -> IndexedTag?,
    ): SavedTags {
        val old = snapshots[kind]
        val (root, suffix) = when (kind) {
            SavedTagKind.NFC -> "/ext/nfc" to ".nfc"
            SavedTagKind.RFID -> "/ext/lfrfid" to ".rfid"
        }
        // Adjacent NFC/RFID calls and requests queued during a refresh share a probe.
        val shared = lastProbe?.let { requestedAt <= it || now() - it < SHARE_MS } == true
        // Even without timestamp support a caller already waiting on this same
        // directory can use the completed read. A later poll must list it again.
        if (!force && shared && old != null && old.complete && old.stamp == null &&
            old.reconciledAt == lastProbe && requestedAt <= old.reconciledAt) {
            return SavedTags(old.files.values.map { it.tag }, true)
        }
        val before = if (!force && shared && lastStamp != null) lastStamp else {
            lastProbe = null
            timestamp()
        }
        if (!force && before != null && old != null && old.complete &&
            old.stamp == before && now() - old.reconciledAt < RECONCILE_MS) {
            if (!shared) lastProbe = now()
            lastStamp = before
            return SavedTags(old.files.values.map { it.tag }, true)
        }

        // Do not validate an old snapshot again after an interrupted or failed refresh.
        lastProbe = null
        if (old != null) snapshots[kind] = old.copy(stamp = null, complete = false)
        val files = linkedMapOf<String, IndexedTag>()
        val pending = ArrayDeque<String>()
        pending.add(root)
        var complete = true
        suspend fun <T> attempt(operation: suspend () -> T): T? {
            currentCoroutineContext().ensureActive()
            return try {
                operation()
            } catch (error: FlipperRpcException) {
                if (error.reason != FlipperRpcException.Reason.REMOTE_ERROR) throw error
                complete = false
                null
            } catch (_: IOException) {
                complete = false
                null
            } catch (_: IllegalArgumentException) {
                complete = false
                null
            }
        }

        while (pending.isNotEmpty()) {
            val directory = pending.removeFirst()
            val entries = if (directory == root) list(root) else attempt { list(directory) } ?: continue
            for (entry in entries) {
                val name = entry.name
                if (!entry.isDirectory && !name.endsWith(suffix, ignoreCase = true)) continue
                attempt {
                    require(name.isNotBlank() && name != "." && name != ".." &&
                        name.all { it.code in 32..126 && it != '/' && it != '\\' })
                    val path = "$directory/$name"
                    if (entry.isDirectory) {
                        if (!name.equals("assets", true) && !name.equals(".cache", true)) pending.add(path)
                    } else {
                        require(entry.sizeBytes in 1..MAX_BYTES)
                        val cached = old?.files?.get(path)
                        val indexed = if (cached != null && cached.size == entry.sizeBytes &&
                            cached.md5 == entry.md5 && MD5.matches(cached.md5)) {
                            cached
                        } else {
                            download(path, entry)
                        }
                        if (indexed != null) files[path] = indexed
                    }
                }
            }
        }

        // A concurrent edit can make even positive matches stale. Discard that entire pass.
        val after = if (before == null) null else timestamp()
        if (before != after) throw IOException("Storage changed while reading saved tags")
        currentCoroutineContext().ensureActive()
        val finished = now()
        snapshots[kind] = Snapshot(files, after, finished, complete)
        lastStamp = after
        lastProbe = finished
        return SavedTags(files.values.map { it.tag }, complete)
    }

    private companion object {
        const val MAX_BYTES = 1024L * 1024
        const val SHARE_MS = 2_000L
        const val RECONCILE_MS = 15 * 60_000L
        val MD5 = Regex("[0-9a-f]{32}")
    }
}

internal data class IndexedTag(val tag: SavedTag, val size: Long, val md5: String)

internal fun parseSavedTag(kind: SavedTagKind, path: String, text: String): SavedTag? {
    val (format, type, value) = when (kind) {
        SavedTagKind.NFC -> Triple("Flipper NFC device", "Device type", "UID")
        SavedTagKind.RFID -> Triple("Flipper RFID key", "Key type", "Data")
    }
    // Dictionaries can contain repeated keys that are meaningful only in tag files.
    val header = text.lineSequence().firstOrNull { it.substringBefore(':').trim() == "Filetype" }
    if (header?.substringAfter(':', "")?.trim() != format) return null
    val fields = mutableMapOf<String, String>()
    for (line in text.lineSequence()) {
        val key = line.substringBefore(':').trim()
        if (key == "Filetype" || key == type || key == value) {
            require(fields.put(key, line.substringAfter(':', "").trim()) == null)
        }
    }
    val tagType = requireNotNull(fields[type])
    val hex = requireNotNull(fields[value])
    val bytes = hex.filterNot { it.isWhitespace() || it == ':' || it == '-' }
    require(tagType.isNotBlank() && bytes.isNotEmpty() && bytes.length % 2 == 0 &&
        bytes.all { it in '0'..'9' || it in 'A'..'F' || it in 'a'..'f' })
    return SavedTag(path, tagType, hex)
}
