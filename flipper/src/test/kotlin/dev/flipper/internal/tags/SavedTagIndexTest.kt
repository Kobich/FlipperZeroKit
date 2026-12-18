package dev.flipper.internal.tags

import dev.flipper.api.model.SavedTag
import dev.flipper.api.model.SavedTagKind
import dev.flipper.api.model.SavedTagKind.NFC
import dev.flipper.api.model.SavedTagKind.RFID
import dev.flipper.api.model.StorageEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class SavedTagIndexTest {
    private var now = 0L
    private var index = SavedTagIndex { now }
    private var stamp: Long? = 1L
    private var probes = 0
    private var lists = 0
    private val downloads = mutableListOf<String>()
    private val files = mutableMapOf("/ext/nfc/a.nfc" to "01", "/ext/lfrfid/b.rfid" to "02")
    private var checksums = true
    private var onList: () -> Unit = {}
    private var onStamp: () -> Unit = {}

    private suspend fun read(kind: SavedTagKind = NFC, force: Boolean = false, started: Long = now) =
        index.read(kind, force, started,
            timestamp = { probes++; onStamp(); stamp },
            list = { directory ->
                lists++
                onList()
                files.filterKeys { it.substringBeforeLast('/') == directory }.map { (path, value) ->
                    StorageEntry(path.substringAfterLast('/'), value == "dir", 100,
                        md5 = value.repeat(16).takeIf { checksums })
                }
            },
            download = { path, entry ->
                downloads.add(path)
                val value = files.getValue(path)
                require(value != "invalid")
                if (value == "foreign") null else IndexedTag(SavedTag(path, "Test", value), entry.sizeBytes, value.repeat(16))
            })

    @Test fun skipsFirmwareFoldersAndKeepsWarmCacheForForeignFiles() = runBlocking {
        for (dir in listOf("assets", ".CACHE", "user")) {
            files["/ext/nfc/$dir"] = "dir"
            files["/ext/nfc/$dir/b.nfc"] = "02"
        }
        files["/ext/nfc/other.nfc"] = "foreign"
        val first = read()
        assertTrue(first.complete)
        assertEquals(2, first.tags.size)
        now += 60_000
        assertEquals(first, read())
        assertEquals(2, lists)
        assertEquals(listOf("/ext/nfc/a.nfc", "/ext/nfc/other.nfc", "/ext/nfc/user/b.nfc"), downloads)
    }

    @Test fun onlyMalformedNativeFilesAreErrors() {
        assertNull(parseSavedTag(NFC, "a", "UID: x\nUID: y"))
        assertNull(parseSavedTag(RFID, "b", "Filetype: Dictionary\nData: x\nData: y"))
        assertThrows(IllegalArgumentException::class.java) {
            parseSavedTag(NFC, "c", "Filetype: Flipper NFC device\nDevice type: UID")
        }
    }

    @Test fun oneProbeForTwoWarmSourcesAndNoDownloads() = runBlocking {
        repeat(19) { files["/ext/nfc/$it.nfc"] = "04" }
        repeat(9) { files["/ext/lfrfid/$it.rfid"] = "05" }
        assertEquals(20, read().tags.size)
        assertEquals(10, read(RFID).tags.size)
        probes = 0
        repeat(2) {
            now += if (it == 0) 60_000 else 300_000
            read()
            read(RFID)
        }
        assertEquals(2, probes)
        assertEquals(2, lists)
        assertEquals(30, downloads.size)
    }

    @Test fun sameSizeEditAddDeleteAndUnrelatedWrites() = runBlocking {
        read()
        read(RFID)
        downloads.clear()
        now += 60_000
        stamp = 2L
        files["/ext/nfc/a.nfc"] = "03"
        files["/ext/nfc/new.nfc"] = "04"
        files.remove("/ext/lfrfid/b.rfid")
        assertEquals(listOf("03", "04"), read().tags.map { it.hex })
        assertTrue(read(RFID).tags.isEmpty())
        now += 60_000
        stamp = 3L
        read()
        assertEquals(listOf("/ext/nfc/a.nfc", "/ext/nfc/new.nfc"), downloads)
    }

    @Test fun forcedPeriodicAndLocalRefreshBypassEqualTimestamp() = runBlocking {
        read()
        files["/ext/nfc/a.nfc"] = "03"
        now += 15 * 60_000
        assertEquals("03", read().tags.single().hex)
        files["/ext/nfc/a.nfc"] = "04"
        assertEquals("04", read(force = true).tags.single().hex)
        index.invalidate()
        files.clear()
        assertTrue(read().tags.isEmpty())
    }

    @Test fun queuedReadSharesProbeButNewSessionStartsEmpty() = runBlocking {
        read()
        val count = probes
        now += 10_000
        read(started = 0)
        assertEquals(count, probes)
        index = SavedTagIndex { now }
        read()
        assertEquals(2, downloads.size)
    }

    @Test fun missingMetadataStillChecksContents() = runBlocking {
        stamp = null
        read()
        read(started = 0)
        assertEquals(1, lists)
        now += 60_000
        read()
        assertEquals(2, lists)
        assertEquals(1, downloads.size)
        checksums = false
        now += 60_000
        read()
        assertEquals(2, downloads.size)
    }

    @Test fun badEntryDoesNotHideGoodNestedFileAndRetries() = runBlocking {
        files["/ext/nfc/folder"] = "dir"
        files["/ext/nfc/folder/z.NFC"] = "invalid"
        files["/ext/nfc/a.shd"] = "aa"
        val first = read()
        assertFalse(first.complete)
        assertEquals(1, first.tags.size)
        files["/ext/nfc/folder/z.NFC"] = "05"
        assertEquals(2, read().tags.size)
        assertEquals(3, downloads.size)
    }

    @Test fun failuresNeverReturnAnUnverifiedSnapshot() = runBlocking {
        read()
        now += 60_000
        onStamp = { throw IOException() }
        try { read(); fail() } catch (_: IOException) {}
        onStamp = {}
        onList = { stamp = 3L }
        try { read(force = true); fail() } catch (_: IOException) {}
        onList = { throw CancellationException() }
        try { read(); fail() } catch (_: CancellationException) {}
        onList = {}
        files.clear()
        assertTrue(read().tags.isEmpty())
    }

    @Test fun readsOnlyIdentificationFields() {
        val nfc = parseSavedTag(NFC, "a", "Filetype: Flipper NFC device\r\nDevice type: UID\r\nUID: 00 01\r\nBlock: unused")
        assertEquals(SavedTag("a", "UID", "00 01"), nfc)
        val rfid = parseSavedTag(RFID, "b", "Filetype: Flipper RFID key\nKey type: EM4100\nData: 00 11 22 33 44")
        assertEquals(SavedTag("b", "EM4100", "00 11 22 33 44"), rfid)
        try { parseSavedTag(RFID, "c", "Filetype: Flipper RFID key\nKey type: EM4100\nData: 123"); fail() }
        catch (_: IllegalArgumentException) {}
    }
}
