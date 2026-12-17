package dev.flipper.internal.io

import android.util.AtomicFile
import dev.flipper.api.model.TransferResult
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal data class UploadedFile(
    val uid: String,
    val path: String,
    val size: Long,
    val md5: String,
    val uploadedAt: Long,
) {
    fun belongsTo(device: String, name: String) = uid == device && path == name
}

/** Separate from temporary-transfer cleanup. Never infer ownership from a directory listing. */
internal class UploadedFiles(directory: File) {
    private val file = AtomicFile(File(directory, "uploaded-files.json"))

    private companion object {
        val lock = Mutex()
    }

    private fun read(): List<UploadedFile> {
        val bytes = try {
            file.readFully()
        } catch (_: FileNotFoundException) {
            return emptyList()
        }
        val array = JSONArray(bytes.toString(Charsets.UTF_8))
        return List(array.length()) { index ->
            val item = array.getJSONObject(index)
            UploadedFile(item.getString("uid"), item.getString("path"), item.getLong("size"),
                item.getString("md5"), item.getLong("uploadedAt"))
        }
    }

    suspend fun forDevice(uid: String): Map<String, UploadedFile> = withContext(Dispatchers.IO) {
        lock.withLock {
            try {
                read().filter { it.uid == uid }.associateBy { it.path }
            } catch (_: IOException) {
                emptyMap()
            } catch (_: org.json.JSONException) {
                emptyMap()
            }
        }
    }

    suspend fun record(uid: String, result: TransferResult) {
        val upload = UploadedFile(uid, result.path, result.bytesTransferred, result.md5, System.currentTimeMillis())
        update { files -> files.filterNot { it.uid == uid && it.path == result.path } + upload }
    }

    suspend fun forget(upload: UploadedFile) = update { it - upload }

    private suspend fun update(change: (List<UploadedFile>) -> List<UploadedFile>) = withContext(Dispatchers.IO) {
        lock.withLock {
            val array = JSONArray()
            for (item in change(read())) {
                array.put(JSONObject().put("uid", item.uid).put("path", item.path).put("size", item.size)
                    .put("md5", item.md5).put("uploadedAt", item.uploadedAt))
            }
            val stream = file.startWrite()
            try {
                stream.write(array.toString().toByteArray())
                file.finishWrite(stream)
            } catch (error: IOException) {
                file.failWrite(stream)
                throw error
            }
        }
    }
}
