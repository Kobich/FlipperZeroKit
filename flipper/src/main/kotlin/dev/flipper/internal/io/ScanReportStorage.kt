package dev.flipper.internal.io

import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class ScanReportStorageException(cause: IOException) : IOException("Could not save scan report", cause)

internal suspend fun saveScanReport(
    filesDir: File,
    directoryName: String,
    request: String,
    bytes: ByteArray,
) = withContext(Dispatchers.IO) {
    val directory = File(filesDir, directoryName)
    val destination = File(directory, "$request.txt")
    try {
        if (!directory.mkdirs() && !directory.isDirectory) throw IOException("Could not create scan directory")
        if (destination.exists()) {
            if (destination.length() == bytes.size.toLong() && destination.readBytes().contentEquals(bytes)) return@withContext
            throw IOException("Conflicting scan report")
        }
        val partial = File.createTempFile(request, ".part", directory)
        try {
            partial.outputStream().use { output ->
                output.write(bytes)
                output.fd.sync()
            }
            if (!partial.renameTo(destination)) throw IOException("Could not publish scan report")
        } finally {
            partial.delete()
        }
    } catch (error: IOException) {
        throw ScanReportStorageException(error)
    }
}
