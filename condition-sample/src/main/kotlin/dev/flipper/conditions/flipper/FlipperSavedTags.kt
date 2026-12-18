package dev.flipper.conditions.flipper

import com.android.appmanager.feature.conditiondatafetcher.NfcData
import com.android.appmanager.feature.conditiondatafetcher.RfidData
import com.android.appmanager.feature.conditiondatafetcher.flipper.FlipperTagSource
import com.android.appmanager.feature.conditiondatafetcher.nfc.NfcTag
import com.android.appmanager.feature.conditiondatafetcher.rfid.RfidTag
import dev.flipper.api.Flipper
import dev.flipper.api.model.SavedTagKind

class FlipperSavedTags(private val client: Flipper) : FlipperTagSource {
    override suspend fun readNfc(): NfcData? = readNfc(forceRefresh = false)

    override suspend fun readRfid(): RfidData? = readRfid(forceRefresh = false)

    suspend fun readNfc(forceRefresh: Boolean): NfcData? =
        client.savedTags(SavedTagKind.NFC, forceRefresh)?.let { result ->
            NfcData(result.tags.map { NfcTag(it.path, it.type, it.hex) }, result.complete)
        }

    suspend fun readRfid(forceRefresh: Boolean): RfidData? =
        client.savedTags(SavedTagKind.RFID, forceRefresh)?.let { result ->
            RfidData(result.tags.map { RfidTag(it.path, it.type, it.hex) }, result.complete)
        }
}
