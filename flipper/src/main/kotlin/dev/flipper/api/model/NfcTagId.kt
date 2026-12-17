package dev.flipper.api.model

/** UID observed by the reader, in uppercase hexadecimal with leading zeroes preserved. */
data class NfcTagId(val technology: Technology, val uidHex: String) {
    enum class Technology {
        ISO14443A,
        ISO14443B,
        ISO15693,
        FELICA,
        ST25TB,
    }
}
