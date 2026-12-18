package com.android.appmanager.feature.conditiondatafetcher.nfc

import com.android.appmanager.feature.conditiondatafetcher.ConditionResult
import com.android.appmanager.feature.conditiondatafetcher.NfcCondition
import com.android.appmanager.feature.conditiondatafetcher.NfcData
import com.android.appmanager.feature.conditiondatafetcher.NfcTagCondition
import com.android.appmanager.feature.conditiondatafetcher.RfidData
import com.android.appmanager.feature.conditiondatafetcher.SourceId
import com.android.appmanager.feature.conditiondatafetcher.UnknownReason
import com.android.appmanager.feature.conditiondatafetcher.flipper.FlipperTagSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.IOException

class NfcFeatureTest {
    private val tag = NfcTag("/ext/nfc/demo.nfc", "Mifare Classic", "00 ab 12 34")
    private val target = NfcTagCondition("mifare classic", "00:AB:12:34")
    private val other = NfcTagCondition("Other", tag.uid)

    private fun feature(read: () -> NfcData?) = NfcFeature(object : FlipperTagSource {
        override suspend fun readNfc() = read()
        override suspend fun readRfid(): RfidData = error("Unexpected Rfid read")
    })

    @Test fun returnsSavedTagsAndMatchesAnyByTypeAndBytes() = runBlocking {
        val data = NfcData(listOf(tag))
        val feature = feature { data }
        assertEquals(SourceId.NFC, feature.getId())
        assertEquals(data, feature.getData())
        val short = NfcTagCondition(tag.deviceType, "ab1234")
        assertEquals(ConditionResult.False, feature.isMeetsCondition(NfcCondition(listOf(other, short))))
        assertEquals(ConditionResult.True, feature.isMeetsCondition(NfcCondition(listOf(other, target))))
    }

    @Test fun emptyConditionSkipsRead() = runBlocking {
        val feature = feature { throw AssertionError("Unexpected read") }
        assertEquals(ConditionResult.False, feature.isMeetsCondition(NfcCondition(emptyList())))
    }

    @Test fun unavailableEmptyAndFailedAreDistinct() = runBlocking {
        val input = NfcCondition(listOf(target))
        assertNull(NfcFeature().getData())
        assertEquals(ConditionResult.Unknown(UnknownReason.SOURCE_UNAVAILABLE),
            feature { null }.isMeetsCondition(input))
        assertEquals(ConditionResult.False, feature { NfcData(emptyList()) }.isMeetsCondition(input))
        assertEquals(ConditionResult.Unknown(UnknownReason.READ_FAILED),
            feature { throw IOException() }.isMeetsCondition(input))
    }

    @Test fun partialListCanOnlyProvePresence() = runBlocking {
        val feature = feature { NfcData(listOf(tag), complete = false) }
        assertEquals(ConditionResult.True, feature.isMeetsCondition(NfcCondition(listOf(target))))
        assertEquals(ConditionResult.Unknown(UnknownReason.READ_FAILED),
            feature.isMeetsCondition(NfcCondition(listOf(other))))
    }

    @Test(expected = CancellationException::class)
    fun propagatesCancellation() {
        runBlocking { feature { throw CancellationException() }.getData() }
    }
}
