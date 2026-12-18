package com.android.appmanager.feature.conditiondatafetcher.flipper

import com.android.appmanager.feature.conditiondatafetcher.Reading
import com.android.appmanager.feature.conditiondatafetcher.UnknownReason
import kotlinx.coroutines.CancellationException

internal fun tagKey(type: String, hex: String): Pair<String, String> {
    val normalizedType = type.trim().lowercase()
    val normalizedHex = hex.filterNot { it.isWhitespace() || it == ':' || it == '-' }.uppercase()
    require(normalizedType.isNotEmpty()) { "Tag type is required" }
    require(normalizedHex.isNotEmpty() && normalizedHex.length % 2 == 0 &&
        normalizedHex.all { it in '0'..'9' || it in 'A'..'F' }) { "Expected hexadecimal bytes" }
    return normalizedType to normalizedHex
}

internal suspend fun <T : Any> readTags(load: suspend () -> T?): Reading<T> = try {
    load()?.let { Reading.Success(it) } ?: Reading.Failure(UnknownReason.SOURCE_UNAVAILABLE)
} catch (error: CancellationException) {
    throw error
} catch (_: SecurityException) {
    Reading.Failure(UnknownReason.PERMISSION_DENIED)
} catch (_: Exception) {
    Reading.Failure(UnknownReason.READ_FAILED)
}
