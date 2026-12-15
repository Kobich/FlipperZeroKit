package dev.flipper.ui.internal.pages.nfc

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import dev.flipper.api.model.NfcTagId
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
    data class Tag(val id: NfcTagId, val remembered: Boolean, val matched: Boolean) : NfcScanState
    data class Failure(val message: Int) : NfcScanState
}

internal class NfcScanViewModel(private val flipper: Flipper, application: Application) : ViewModel() {
    private val preferences = application.getSharedPreferences("flipper_nfc", Context.MODE_PRIVATE)
    private val mutableState = MutableStateFlow<NfcScanState>(NfcScanState.Idle)
    val state = mutableState.asStateFlow()

    fun scan() {
        if (mutableState.value == NfcScanState.Scanning) return
        mutableState.value = NfcScanState.Scanning
        viewModelScope.launch {
            mutableState.value = try {
                val tag = flipper.scanNfcUid()
                if (tag == null) NfcScanState.NoTag else {
                    val known = preferences.getBoolean(tag.preferenceKey, false)
                    NfcScanState.Tag(tag, remembered = known, matched = known)
                }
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

    fun toggleRemembered() {
        val tag = mutableState.value as? NfcScanState.Tag ?: return
        val edit = preferences.edit()
        if (tag.remembered) edit.remove(tag.id.preferenceKey) else edit.putBoolean(tag.id.preferenceKey, true)
        edit.apply()
        mutableState.value = tag.copy(remembered = !tag.remembered, matched = false)
    }

    private val NfcTagId.preferenceKey: String get() = "${technology.name}:$uidHex"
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
                is NfcScanState.Failure -> Text(stringResource(current.message), color = MaterialTheme.colorScheme.error)
                is NfcScanState.Tag -> {
                    Text(stringResource(R.string.flipper_nfc_scan_tag, current.id.technology.name, current.id.uidHex))
                    Text(stringResource(R.string.flipper_nfc_scan_saved), style = MaterialTheme.typography.bodySmall)
                    if (current.matched) Text(stringResource(R.string.flipper_nfc_scan_greeting))
                    val action = if (current.remembered) R.string.flipper_nfc_scan_forget else R.string.flipper_nfc_scan_remember
                    TextButton(onClick = viewModel::toggleRemembered) { Text(stringResource(action)) }
                }
            }
        }
    }
}
