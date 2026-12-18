package com.android.appmanager.feature.conditiondatafetcher.nfc

import com.android.appmanager.feature.conditiondatafetcher.flipper.tagKey

data class NfcTag(val path: String, val deviceType: String, val uid: String) {
    internal val key = tagKey(deviceType, uid)
}
