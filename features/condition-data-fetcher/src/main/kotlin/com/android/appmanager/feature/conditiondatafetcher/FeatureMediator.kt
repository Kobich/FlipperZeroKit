package com.android.appmanager.feature.conditiondatafetcher

import android.content.Context
import com.android.appmanager.feature.conditiondatafetcher.bluetooth.BluetoothConnectedDevicesFeature
import com.android.appmanager.feature.conditiondatafetcher.bluetooth.NearbyBluetoothDevicesFeature
import com.android.appmanager.feature.conditiondatafetcher.flipper.FlipperTagSource
import com.android.appmanager.feature.conditiondatafetcher.location.LocationFeature
import com.android.appmanager.feature.conditiondatafetcher.nfc.NfcFeature
import com.android.appmanager.feature.conditiondatafetcher.rfid.RfidFeature
import com.android.appmanager.feature.conditiondatafetcher.time.TimeFeature
import com.android.appmanager.feature.conditiondatafetcher.wifi.WifiNetworksFeature

/**
 * One entry point over all features: routes a [ConditionInput] to its feature and reads data by [SourceId].
 * The `when`s are exhaustive, so a new input or source does not compile until it is routed here.
 */
class FeatureMediator(
    private val time: TimeFeature,
    private val geo: LocationFeature,
    private val wifiFound: WifiNetworksFeature,
    private val btFound: NearbyBluetoothDevicesFeature,
    private val btConnected: BluetoothConnectedDevicesFeature,
    private val nfc: NfcFeature,
    private val rfid: RfidFeature
) {
    constructor(context: Context, flipper: FlipperTagSource? = null) : this(
        time = TimeFeature(context),
        geo = LocationFeature(context),
        wifiFound = WifiNetworksFeature(context),
        btFound = NearbyBluetoothDevicesFeature(context),
        btConnected = BluetoothConnectedDevicesFeature(context),
        nfc = NfcFeature(flipper),
        rfid = RfidFeature(flipper)
    )

    val features: Map<SourceId, Feature> = listOf(
        time, geo, wifiFound, btFound, btConnected, nfc, rfid
    ).associateBy { it.getId() }

    suspend fun getData(id: SourceId): DataType? = when (id) {
        SourceId.TIME -> time.getData()
        SourceId.GEO -> geo.getData()
        SourceId.WIFI_FOUND -> wifiFound.getData()
        SourceId.BT_FOUND -> btFound.getData()
        SourceId.BT_CONNECTED -> btConnected.getData()
        SourceId.NFC -> nfc.getData()
        SourceId.RFID -> rfid.getData()
    }

    suspend fun isMeetsCondition(input: ConditionInput): ConditionResult = when (input) {
        is TimeCondition -> time.isMeetsCondition(input)
        is GeoCondition -> geo.isMeetsCondition(input)
        is WifiFoundCondition -> wifiFound.isMeetsCondition(input)
        is BtFoundCondition -> btFound.isMeetsCondition(input)
        is BtConnectedCondition -> btConnected.isMeetsCondition(input)
        is NfcCondition -> nfc.isMeetsCondition(input)
        is RfidCondition -> rfid.isMeetsCondition(input)
    }
}
