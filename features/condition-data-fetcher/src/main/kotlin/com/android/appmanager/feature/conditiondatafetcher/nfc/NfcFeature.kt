package com.android.appmanager.feature.conditiondatafetcher.nfc

import com.android.appmanager.feature.conditiondatafetcher.ConditionFeature
import com.android.appmanager.feature.conditiondatafetcher.ConditionResult
import com.android.appmanager.feature.conditiondatafetcher.DataFeature
import com.android.appmanager.feature.conditiondatafetcher.NfcCondition
import com.android.appmanager.feature.conditiondatafetcher.NfcData
import com.android.appmanager.feature.conditiondatafetcher.Reading
import com.android.appmanager.feature.conditiondatafetcher.SourceId
import com.android.appmanager.feature.conditiondatafetcher.UnknownReason
import com.android.appmanager.feature.conditiondatafetcher.flipper.FlipperTagSource
import com.android.appmanager.feature.conditiondatafetcher.flipper.readTags
import com.android.appmanager.feature.conditiondatafetcher.valueOrNull

class NfcFeature(private val flipper: FlipperTagSource? = null) :
    DataFeature<NfcData>,
    ConditionFeature<NfcCondition> {

    override fun getId() = SourceId.NFC

    override suspend fun getData(): NfcData? = readNfcTags().valueOrNull()

    override suspend fun isMeetsCondition(input: NfcCondition): ConditionResult {
        if (input.tags.isEmpty()) return ConditionResult.False

        val data = when (val reading = readNfcTags()) {
            is Reading.Failure -> return ConditionResult.Unknown(reading.reason)
            is Reading.Success -> reading.value
        }

        val wanted = input.tags.mapTo(HashSet()) { it.key }
        if (data.tags.any { it.key in wanted }) return ConditionResult.True
        if (!data.complete) return ConditionResult.Unknown(UnknownReason.READ_FAILED)
        return ConditionResult.False
    }

    private suspend fun readNfcTags(): Reading<NfcData> = readTags { flipper?.readNfc() }
}
