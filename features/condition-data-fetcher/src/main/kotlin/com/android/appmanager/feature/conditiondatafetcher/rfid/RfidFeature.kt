package com.android.appmanager.feature.conditiondatafetcher.rfid

import com.android.appmanager.feature.conditiondatafetcher.ConditionFeature
import com.android.appmanager.feature.conditiondatafetcher.ConditionResult
import com.android.appmanager.feature.conditiondatafetcher.DataFeature
import com.android.appmanager.feature.conditiondatafetcher.RfidCondition
import com.android.appmanager.feature.conditiondatafetcher.RfidData
import com.android.appmanager.feature.conditiondatafetcher.Reading
import com.android.appmanager.feature.conditiondatafetcher.SourceId
import com.android.appmanager.feature.conditiondatafetcher.UnknownReason
import com.android.appmanager.feature.conditiondatafetcher.flipper.FlipperTagSource
import com.android.appmanager.feature.conditiondatafetcher.flipper.readTags
import com.android.appmanager.feature.conditiondatafetcher.valueOrNull

class RfidFeature(private val flipper: FlipperTagSource? = null) :
    DataFeature<RfidData>,
    ConditionFeature<RfidCondition> {

    override fun getId() = SourceId.RFID

    override suspend fun getData(): RfidData? = readRfidTags().valueOrNull()

    override suspend fun isMeetsCondition(input: RfidCondition): ConditionResult {
        if (input.tags.isEmpty()) return ConditionResult.False

        val data = when (val reading = readRfidTags()) {
            is Reading.Failure -> return ConditionResult.Unknown(reading.reason)
            is Reading.Success -> reading.value
        }

        val wanted = input.tags.mapTo(HashSet()) { it.key }
        if (data.tags.any { it.key in wanted }) return ConditionResult.True
        if (!data.complete) return ConditionResult.Unknown(UnknownReason.READ_FAILED)
        return ConditionResult.False
    }

    private suspend fun readRfidTags(): Reading<RfidData> = readTags { flipper?.readRfid() }
}
