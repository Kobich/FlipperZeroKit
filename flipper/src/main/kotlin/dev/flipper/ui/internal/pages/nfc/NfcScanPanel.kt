package dev.flipper.ui.internal.pages.nfc

import androidx.compose.foundation.layout.Box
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
import dev.flipper.internal.io.NfcScanStorageException
import dev.flipper.ui.internal.components.InfoPanel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal sealed interface NfcScanState {
    data object Idle : NfcScanState
    data object Scanning : NfcScanState
    data object NoTag : NfcScanState
    data object Saved : NfcScanState
    data class Failure(val message: Int) : NfcScanState
}

internal class NfcScanViewModel(private val flipper: Flipper) : ViewModel() {
    private val mutableState = MutableStateFlow<NfcScanState>(NfcScanState.Idle)
    val state = mutableState.asStateFlow()

    fun scan() {
        if (mutableState.value == NfcScanState.Scanning) return
        mutableState.value = NfcScanState.Scanning
        viewModelScope.launch {
            mutableState.value = try {
                if (flipper.scanNfcUid() == null) NfcScanState.NoTag else NfcScanState.Saved
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: NfcScanStorageException) {
                NfcScanState.Failure(R.string.flipper_nfc_scan_save_failed)
            } catch (failure: Exception) {
                val message = when ((failure as? FlipperRpcException)?.statusCode) {
                    CommandStatus.ERROR_STORAGE_NOT_EXIST_VALUE -> R.string.flipper_nfc_scan_install
                    CommandStatus.ERROR_APP_SYSTEM_LOCKED_VALUE -> R.string.flipper_nfc_scan_busy
                    CommandStatus.ERROR_APP_CANT_START_VALUE -> R.string.flipper_nfc_scan_cannot_start
                    else -> R.string.flipper_nfc_scan_failed
                }
                NfcScanState.Failure(message)
            }
        }
    }
}

@Composable
internal fun NfcScanPanel(viewModel: NfcScanViewModel, enabled: Boolean) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        InfoPanel {
            Button(onClick = viewModel::scan, enabled = enabled && state != NfcScanState.Scanning) {
                Text(stringResource(R.string.flipper_nfc_scan))
            }
            when (val current = state) {
                NfcScanState.Idle -> Unit
                NfcScanState.Scanning -> {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(stringResource(R.string.flipper_nfc_scan_waiting))
                }
                NfcScanState.NoTag -> Text(stringResource(R.string.flipper_nfc_scan_no_tag))
                NfcScanState.Saved -> Text(stringResource(R.string.flipper_nfc_scan_saved))
                is NfcScanState.Failure -> Text(stringResource(current.message), color = MaterialTheme.colorScheme.error)
            }
        }
    }
}
