package dev.flipper.api.model

enum class SavedTagKind { NFC, RFID }

/** Only identification fields. No file contents or card memory are retained. */
data class SavedTag(val path: String, val type: String, val hex: String)

data class SavedTags(val tags: List<SavedTag>, val complete: Boolean)
