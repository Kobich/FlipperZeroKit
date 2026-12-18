package dev.flipper.api.model

/** SAVED confirms a native file, not support for a particular emulation protocol. */
enum class DeviceScanResult { SAVED, LIMITED, NOT_SAVED }

enum class SavedTagKind { NFC, RFID }

/** Only identification fields. No file contents or card memory are retained. */
data class SavedTag(val path: String, val type: String, val hex: String)

data class SavedTags(val tags: List<SavedTag>, val complete: Boolean)
