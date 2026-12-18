package com.android.appmanager.feature.conditiondatafetcher.flipper

import com.android.appmanager.feature.conditiondatafetcher.NfcData
import com.android.appmanager.feature.conditiondatafetcher.RfidData

/** Reads files on the connected Flipper. Null means unavailable, an empty list means no files. */
interface FlipperTagSource {
    suspend fun readNfc(): NfcData?
    suspend fun readRfid(): RfidData?
}
