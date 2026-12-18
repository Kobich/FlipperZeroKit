package dev.flipper.conditions.featuretest

import android.Manifest
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.android.appmanager.feature.conditiondatafetcher.BtConnectedCondition
import com.android.appmanager.feature.conditiondatafetcher.BtConnectedData
import com.android.appmanager.feature.conditiondatafetcher.BtFoundCondition
import com.android.appmanager.feature.conditiondatafetcher.BtFoundData
import com.android.appmanager.feature.conditiondatafetcher.FeatureMediator
import com.android.appmanager.feature.conditiondatafetcher.GeoCondition
import com.android.appmanager.feature.conditiondatafetcher.NfcCondition
import com.android.appmanager.feature.conditiondatafetcher.NfcTagCondition
import com.android.appmanager.feature.conditiondatafetcher.RfidCondition
import com.android.appmanager.feature.conditiondatafetcher.RfidTagCondition
import com.android.appmanager.feature.conditiondatafetcher.SourceId
import com.android.appmanager.feature.conditiondatafetcher.TimeCondition
import com.android.appmanager.feature.conditiondatafetcher.TimePeriod
import com.android.appmanager.feature.conditiondatafetcher.WifiFoundCondition
import com.android.appmanager.feature.conditiondatafetcher.WifiFoundData
import com.android.appmanager.feature.conditiondatafetcher.WifiNetworkCondition
import com.android.appmanager.feature.conditiondatafetcher.bluetooth.BluetoothConnectedDevicesFeature
import com.android.appmanager.feature.conditiondatafetcher.bluetooth.NearbyBluetoothDevicesFeature
import com.android.appmanager.feature.conditiondatafetcher.location.GeoZone
import com.android.appmanager.feature.conditiondatafetcher.location.LocationFeature
import com.android.appmanager.feature.conditiondatafetcher.time.TimeFeature
import com.android.appmanager.feature.conditiondatafetcher.wifi.WifiNetworksFeature
import dev.flipper.conditions.flipper.FlipperSavedTags
import dev.flipper.api.Flipper
import dev.flipper.api.model.RpcStatus
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val PERMISSIONS = arrayOf(
    Manifest.permission.ACCESS_COARSE_LOCATION,
    Manifest.permission.ACCESS_FINE_LOCATION,
    Manifest.permission.BLUETOOTH_SCAN,
    Manifest.permission.BLUETOOTH_CONNECT
)

/** Manual testing: calls every feature and shows the raw result. */
@Composable
fun FeatureTestScreen(client: Flipper) {
    val context = LocalContext.current.applicationContext
    val wifi = remember { WifiNetworksFeature(context) }
    val connectedBluetooth = remember { BluetoothConnectedDevicesFeature(context) }
    val nearbyBluetooth = remember { NearbyBluetoothDevicesFeature(context) }
    val locationTrace = remember { mutableStateListOf<String>() }
    val time = remember { TimeFeature(context) }

    Scaffold { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            PermissionsCard()
            FlipperCards(client)

            FeatureCard(title = "Wi-Fi networks") {
                var names by remember { mutableStateOf("") }
                NamesField(value = names, onValueChange = { names = it }, label = "Networks: name or name|bssid")
                FeatureAction(label = "getData") { wifi.getData() }
                FeatureAction(label = "isMeetsCondition") { wifi.isMeetsCondition(WifiFoundCondition(names.toWifiNetworks())) }
            }

            FeatureCard(title = "Connected Bluetooth devices") {
                var names by remember { mutableStateOf("") }
                NamesField(value = names, onValueChange = { names = it }, label = "Device names")
                FeatureAction(label = "getData") { connectedBluetooth.getData() }
                FeatureAction(label = "isMeetsCondition") { connectedBluetooth.isMeetsCondition(BtConnectedCondition(names.toNames())) }
            }

            FeatureCard(title = "Nearby Bluetooth devices") {
                Text(
                    text = "Up to 10 s per call, at most once per 30 s",
                    style = MaterialTheme.typography.bodySmall
                )
                var names by remember { mutableStateOf("") }
                NamesField(value = names, onValueChange = { names = it }, label = "Device names")
                FeatureAction(label = "getData") { nearbyBluetooth.getData() }
                FeatureAction(label = "isMeetsCondition") { nearbyBluetooth.isMeetsCondition(BtFoundCondition(names.toNames())) }
            }

            FeatureCard(title = "Location") {
                var windowSeconds by remember { mutableStateOf("20") }
                OutlinedTextField(
                    value = windowSeconds,
                    onValueChange = { windowSeconds = it },
                    label = { Text("Wait for fixes, seconds (GPS without SIM may need 60-180)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                fun location(): LocationFeature {
                    locationTrace.clear()
                    val seconds = windowSeconds.toLongOrNull()
                    require(seconds != null && seconds > 0) { "Wait must be a positive number of seconds" }
                    return LocationFeature(context, window = seconds.seconds, trace = { line -> locationTrace += line })
                }
                var zones by remember { mutableStateOf("55.7558, 37.6173, 100") }
                OutlinedTextField(
                    value = zones,
                    onValueChange = { zones = it },
                    label = { Text("Zones: latitude, longitude, radius in meters; one per line") },
                    modifier = Modifier.fillMaxWidth()
                )
                FeatureAction(label = "getData") { location().getData() }
                FeatureAction(label = "isMeetsCondition") { location().isMeetsCondition(GeoCondition(zones.toZones())) }
                if (locationTrace.isNotEmpty()) {
                    Text(text = "Steps:", style = MaterialTheme.typography.labelMedium)
                    Text(text = locationTrace.joinToString("\n"), style = MaterialTheme.typography.bodySmall)
                }
            }

            FeatureCard(title = "Time") {
                var start by remember { mutableStateOf(nowShifted(hours = -1)) }
                var end by remember { mutableStateOf(nowShifted(hours = 1)) }
                OutlinedTextField(
                    value = start,
                    onValueChange = { start = it },
                    label = { Text("Start, ISO 8601") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = end,
                    onValueChange = { end = it },
                    label = { Text("End, ISO 8601") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                FeatureAction(label = "getData") { time.getData() }
                FeatureAction(label = "isMeetsCondition") { time.isMeetsCondition(TimeCondition(listOf(TimePeriod(start, end)))) }
            }
        }
    }
}

@Composable
private fun PermissionsCard() {
    var result by remember { mutableStateOf<String?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        result = granted.entries.joinToString("\n") { (permission, isGranted) ->
            "${permission.substringAfterLast('.')}: ${if (isGranted) "granted" else "denied"}"
        }
    }

    FeatureCard(title = "Permissions") {
        Button(onClick = { launcher.launch(PERMISSIONS) }) {
            Text(text = "Request permissions")
        }
        result?.let { Text(text = it, style = MaterialTheme.typography.bodySmall) }
    }
}

@Composable
private fun FeatureCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(text = title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun NamesField(value: String, onValueChange: (String) -> Unit, label: String) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text("$label, comma separated") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun FeatureAction(label: String, action: suspend () -> Any?) {
    val scope = rememberCoroutineScope()
    var isRunning by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }

    Button(
        onClick = {
            isRunning = true
            scope.launch {
                val startMillis = SystemClock.elapsedRealtime()
                val text = try {
                    action().toDisplayText()
                } catch (error: CancellationException) {
                    throw error
                } catch (error: IllegalArgumentException) {
                    "Invalid input: ${error.message}"
                } catch (error: Exception) {
                    "Error: ${error::class.simpleName}: ${error.message}"
                }
                val elapsedMillis = SystemClock.elapsedRealtime() - startMillis
                result = "$text\n($elapsedMillis ms)"
                isRunning = false
            }
        },
        enabled = !isRunning
    ) {
        Text(text = label)
    }
    if (isRunning) {
        CircularProgressIndicator()
    } else {
        result?.let { Text(text = it, style = MaterialTheme.typography.bodySmall) }
    }
}

private fun Any?.toDisplayText(): String = when (this) {
    null -> "null"
    is WifiFoundData -> networks.toDisplayText()
    is BtFoundData -> devices.toDisplayText()
    is BtConnectedData -> devices.toDisplayText()
    is List<*> -> if (isEmpty()) "empty list" else "$size items:\n" + joinToString("\n")
    else -> toString()
}

private fun String.toNames(): List<String> = split(',').map { it.trim() }.filter { it.isNotEmpty() }

private fun String.toWifiNetworks(): List<WifiNetworkCondition> = toNames().map { entry ->
    val name = entry.substringBefore('|').trim()
    val bssid = entry.substringAfter('|', missingDelimiterValue = "").trim().ifEmpty { null }
    WifiNetworkCondition(name = name, bssid = bssid)
}

private fun String.toZones(): List<GeoZone> = lines()
    .filter { it.isNotBlank() }
    .map { line ->
        val parts = line.split(',').map { it.trim() }
        val latitude = parts.getOrNull(0)?.toDoubleOrNull()
        val longitude = parts.getOrNull(1)?.toDoubleOrNull()
        val radius = parts.getOrNull(2)?.toIntOrNull()
        require(parts.size == 3 && latitude != null && longitude != null && radius != null) {
            "Each zone line must be: latitude, longitude, radius in whole meters ($line)"
        }
        GeoZone(latitude = latitude, longitude = longitude, radiusMeters = radius)
    }

private fun nowShifted(hours: Long): String {
    return ZonedDateTime.now()
        .plusHours(hours)
        .truncatedTo(ChronoUnit.SECONDS)
        .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME)
}

@Composable
private fun FlipperCards(client: Flipper) {
    val context = LocalContext.current.applicationContext
    val tags = remember(client) { FlipperSavedTags(client) }
    val mediator = remember(tags) { FeatureMediator(context, flipper = tags) }
    val connection by client.connection.collectAsState()
    val rpc by client.rpcStatus.collectAsState()

    FeatureCard(title = "Flipper Zero") {
        Text("$connection · RPC $rpc")
        if (rpc != RpcStatus.ACTIVE) {
            Text("Connect on the Flipper tab to check saved NFC and RFID tags.")
        }
    }

    if (rpc == RpcStatus.ACTIVE) key(connection) {
        FeatureCard(title = "Saved NFC") {
            var input by remember { mutableStateOf("") }
            NamesField(input, { input = it }, "Device type|UID")
            FeatureAction("getData") { mediator.getData(SourceId.NFC) }
            FeatureAction("Refresh from Flipper") { tags.readNfc(forceRefresh = true) }
            FeatureAction("isMeetsCondition") { mediator.isMeetsCondition(NfcCondition(input.toTags(::NfcTagCondition))) }
        }
        FeatureCard(title = "Saved RFID") {
            var input by remember { mutableStateOf("") }
            NamesField(input, { input = it }, "Key type|Data")
            FeatureAction("getData") { mediator.getData(SourceId.RFID) }
            FeatureAction("Refresh from Flipper") { tags.readRfid(forceRefresh = true) }
            FeatureAction("isMeetsCondition") { mediator.isMeetsCondition(RfidCondition(input.toTags(::RfidTagCondition))) }
        }
    }
}

private fun <T> String.toTags(create: (String, String) -> T) = toNames().map {
    require('|' in it) { "Expected type|hex" }
    create(it.substringBefore('|').trim(), it.substringAfter('|').trim())
}
