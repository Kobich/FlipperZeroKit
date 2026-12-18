package com.android.appmanager.feature.conditiondatafetcher.rfid

import com.android.appmanager.feature.conditiondatafetcher.ConditionResult
import com.android.appmanager.feature.conditiondatafetcher.RfidCondition
import com.android.appmanager.feature.conditiondatafetcher.RfidData
import com.android.appmanager.feature.conditiondatafetcher.RfidTagCondition
import com.android.appmanager.feature.conditiondatafetcher.NfcData
import com.android.appmanager.feature.conditiondatafetcher.SourceId
import com.android.appmanager.feature.conditiondatafetcher.UnknownReason
import com.android.appmanager.feature.conditiondatafetcher.flipper.FlipperTagSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.IOException

class RfidFeatureTest {
    private val tag = RfidTag("/ext/lfrfid/demo.rfid", "EM4100", "00 ab 12 34")
    private val target = RfidTagCondition("em4100", "00:AB:12:34")
    private val other = RfidTagCondition("Other", tag.data)

    private fun feature(read: () -> RfidData?) = RfidFeature(object : FlipperTagSource {
        override suspend fun readRfid() = read()
        override suspend fun readNfc(): NfcData = error("Unexpected Nfc read")
    })

    @Test fun returnsSavedTagsAndMatchesAnyByTypeAndBytes() = runBlocking {
        val data = RfidData(listOf(tag))
        val feature = feature { data }
        assertEquals(SourceId.RFID, feature.getId())
        assertEquals(data, feature.getData())
        val short = RfidTagCondition(tag.keyType, "ab1234")
        assertEquals(ConditionResult.False, feature.isMeetsCondition(RfidCondition(listOf(other, short))))
        assertEquals(ConditionResult.True, feature.isMeetsCondition(RfidCondition(listOf(other, target))))
    }

    @Test fun emptyConditionSkipsRead() = runBlocking {
        val feature = feature { throw AssertionError("Unexpected read") }
        assertEquals(ConditionResult.False, feature.isMeetsCondition(RfidCondition(emptyList())))
    }

    @Test fun unavailableEmptyAndFailedAreDistinct() = runBlocking {
        val input = RfidCondition(listOf(target))
        assertNull(RfidFeature().getData())
        assertEquals(ConditionResult.Unknown(UnknownReason.SOURCE_UNAVAILABLE),
            feature { null }.isMeetsCondition(input))
        assertEquals(ConditionResult.False, feature { RfidData(emptyList()) }.isMeetsCondition(input))
        assertEquals(ConditionResult.Unknown(UnknownReason.READ_FAILED),
            feature { throw IOException() }.isMeetsCondition(input))
    }

    @Test fun partialListCanOnlyProvePresence() = runBlocking {
        val feature = feature { RfidData(listOf(tag), complete = false) }
        assertEquals(ConditionResult.True, feature.isMeetsCondition(RfidCondition(listOf(target))))
        assertEquals(ConditionResult.Unknown(UnknownReason.READ_FAILED),
            feature.isMeetsCondition(RfidCondition(listOf(other))))
    }

    @Test(expected = CancellationException::class)
    fun propagatesCancellation() {
        runBlocking { feature { throw CancellationException() }.getData() }
    }
}
