package dev.flipper.ui.internal.pages.files

import android.net.Uri
import dev.flipper.api.model.StorageEntry

internal data class SelectedUpload(val uri: Uri, val originalName: String, val sizeBytes: Long?)

internal data class FileDeletion(val folder: String, val file: StorageEntry, val deviceAddress: String) {
    val path: String get() = "${folder.trimEnd('/')}/${file.name}"
}

internal fun isValidUploadName(name: String): Boolean =
    name.isNotBlank() && name.length <= 255 && name != "." && name != ".." &&
        name.all { it.code in 32..126 && it != '/' && it != '\\' }

internal enum class TransferOutcome { SUCCEEDED, FAILED, CANCELED }

internal data class TransferUi(val id: Long, val title: String, val bytes: Long = 0, val total: Long? = null,
    val message: String = "Preparing…", val outcome: TransferOutcome? = null, val userCancelable: Boolean = false,
    val isCleaningUp: Boolean = false, val outputUri: String? = null, val outputName: String? = null, val diagnostic: String? = null) {
    val active: Boolean get() = outcome == null
    val successful: Boolean get() = outcome == TransferOutcome.SUCCEEDED
    val canCancel: Boolean get() = active && userCancelable && !isCleaningUp
}

internal data class FilesUiState(
    val rpcReady: Boolean = false,
    val path: String = "/ext",
    val isLoading: Boolean = false,
    val hasLoaded: Boolean = false,
    val isPreparingUpload: Boolean = false,
    val isPreparingDownload: Boolean = false,
    val transferBusy: Boolean = false,
    val files: List<StorageEntry> = emptyList(),
    val error: String? = null,
    val cleanupStatus: String = "",
    val transfer: TransferUi? = null,
    val upload: SelectedUpload? = null,
    val showUploadDialog: Boolean = false,
    val deviceAddress: String? = null,
    val pendingDeletion: FileDeletion? = null,
    val deleting: FileDeletion? = null,
    val deletedFileName: String? = null,
    val deletionError: String? = null,
) {
    val isPreparingDocument: Boolean get() = isPreparingUpload || isPreparingDownload
    val canBrowse: Boolean get() = rpcReady && !isPreparingDocument && !transferBusy && deleting == null
}
