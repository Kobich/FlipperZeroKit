package com.android.appmanager.feature.conditiondatafetcher.rfid

import com.android.appmanager.feature.conditiondatafetcher.flipper.tagKey

data class RfidTag(val path: String, val keyType: String, val data: String) {
    internal val key = tagKey(keyType, data)
}
