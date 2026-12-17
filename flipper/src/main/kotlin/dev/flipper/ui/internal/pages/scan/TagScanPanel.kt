package dev.flipper.ui.internal.pages.scan

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.flipperdevices.protobuf.FlipperProto.CommandStatus
import dev.flipper.R
import dev.flipper.api.Flipper
import dev.flipper.api.model.FlipperRpcException
import dev.flipper.internal.io.ScanReportStorageException
import dev.flipper.ui.internal.components.InfoPanel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal enum class ScanMode(
    val button: Int,
    val waiting: Int,
    val noTag: Int,
    val install: Int,
    val cannotStart: Int,
    val failed: Int,
    val saveFailed: Int,
) {
    NFC(
        R.string.flipper_nfc_scan,
        R.string.flipper_nfc_scan_waiting,
        R.string.flipper_nfc_scan_no_tag,
        R.string.flipper_nfc_scan_install,
        R.string.flipper_nfc_scan_cannot_start,
        R.string.flipper_nfc_scan_failed,
        R.string.flipper_nfc_scan_save_failed,
    ),
    RFID(
        R.string.flipper_rfid_scan,
        R.string.flipper_rfid_scan_waiting,
        R.string.flipper_rfid_scan_no_tag,
        R.string.flipper_rfid_scan_install,
        R.string.flipper_rfid_scan_cannot_start,
        R.string.flipper_rfid_scan_failed,
        R.string.flipper_rfid_scan_save_failed,
    ),
}

internal sealed interface TagScanState {
    data object Idle : TagScanState
    data class Scanning(val mode: ScanMode) : TagScanState
    data class NoTag(val mode: ScanMode) : TagScanState
    data object Saved : TagScanState
    data class Failure(val message: Int) : TagScanState
}

internal data class TagScanPanelState(
    val scan: TagScanState = TagScanState.Idle,
    val previousReportSaved: Boolean = false,
)

internal class TagScanViewModel(private val flipper: Flipper) : ViewModel() {
    private val mutableState = MutableStateFlow(TagScanPanelState())
    val state = mutableState.asStateFlow()

    fun scan(mode: ScanMode) {
        if (mutableState.value.scan is TagScanState.Scanning) return
        mutableState.value = TagScanPanelState(scan = TagScanState.Scanning(mode))
        viewModelScope.launch {
            val onReportRecovered = { mutableState.update { it.copy(previousReportSaved = true) } }
            val result = try {
                val saved = when (mode) {
                    ScanMode.NFC -> flipper.scanNfcUid(onReportRecovered) != null
                    ScanMode.RFID -> flipper.scanRfid(onReportRecovered)
                }
                if (saved) TagScanState.Saved else TagScanState.NoTag(mode)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: dev.flipper.internal.rpc.CardSaveException) {
                TagScanState.Failure(R.string.flipper_scan_sd_failed)
            } catch (_: ScanReportStorageException) {
                TagScanState.Failure(mode.saveFailed)
            } catch (failure: Exception) {
                val message = when ((failure as? FlipperRpcException)?.statusCode) {
                    CommandStatus.ERROR_STORAGE_NOT_EXIST_VALUE -> mode.install
                    CommandStatus.ERROR_APP_SYSTEM_LOCKED_VALUE -> R.string.flipper_scan_busy
                    CommandStatus.ERROR_APP_CANT_START_VALUE -> mode.cannotStart
                    else -> mode.failed
                }
                TagScanState.Failure(message)
            }
            mutableState.update { it.copy(scan = result) }
        }
    }
}

@Composable
internal fun TagScanPanel(viewModel: TagScanViewModel, enabled: Boolean) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        InfoPanel {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (mode in ScanMode.entries) {
                    Button(onClick = { viewModel.scan(mode) }, enabled = enabled && state.scan !is TagScanState.Scanning) {
                        Text(stringResource(mode.button))
                    }
                }
            }
            if (state.previousReportSaved) {
                Text(stringResource(R.string.flipper_scan_previous_saved))
            }
            when (val current = state.scan) {
                TagScanState.Idle -> Unit
                is TagScanState.Scanning -> {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(stringResource(current.mode.waiting))
                }
                is TagScanState.NoTag -> Text(stringResource(current.mode.noTag))
                TagScanState.Saved -> Text(stringResource(R.string.flipper_scan_saved))
                is TagScanState.Failure -> Text(stringResource(current.message), color = MaterialTheme.colorScheme.error)
            }
        }
    }
}
