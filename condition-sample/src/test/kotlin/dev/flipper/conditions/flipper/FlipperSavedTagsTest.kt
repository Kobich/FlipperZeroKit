package dev.flipper.conditions.flipper

import com.android.appmanager.feature.conditiondatafetcher.nfc.NfcTag
import com.android.appmanager.feature.conditiondatafetcher.rfid.RfidTag
import dev.flipper.api.Flipper
import dev.flipper.api.model.SavedTag
import dev.flipper.api.model.SavedTagKind
import dev.flipper.api.model.SavedTags
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.lang.reflect.Proxy

class FlipperSavedTagsTest {
    private fun adapter(answer: (SavedTagKind, Boolean) -> SavedTags?): FlipperSavedTags {
        val client = Proxy.newProxyInstance(Flipper::class.java.classLoader, arrayOf(Flipper::class.java)) { _, method, args ->
            check(method.name == "savedTags")
            answer(args[0] as SavedTagKind, args[1] as Boolean)
        }
        return FlipperSavedTags(client as Flipper)
    }

    @Test fun mapsNfcFieldsAndCompleteness() = runBlocking {
        val source = adapter { kind, force ->
            assertEquals(SavedTagKind.NFC, kind)
            assertFalse(force)
            SavedTags(listOf(SavedTag("a.nfc", "UID", "01 02 03 04")), false)
        }
        val result = checkNotNull(source.readNfc())
        assertFalse(result.complete)
        assertEquals(NfcTag("a.nfc", "UID", "01 02 03 04"), result.tags.single())
    }

    @Test fun forwardsManualRefreshAndDisconnection() = runBlocking {
        val source = adapter { kind, force ->
            assertEquals(SavedTagKind.RFID, kind)
            if (force) SavedTags(listOf(SavedTag("a.rfid", "EM4100", "00 11 22 33 44")), true) else null
        }
        assertNull(source.readRfid())
        val result = checkNotNull(source.readRfid(forceRefresh = true))
        assertTrue(result.complete)
        assertEquals(RfidTag("a.rfid", "EM4100", "00 11 22 33 44"), result.tags.single())
    }
}
