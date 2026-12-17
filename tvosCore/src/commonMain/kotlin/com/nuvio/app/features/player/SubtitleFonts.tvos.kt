package com.nuvio.app.features.player

/**
 * Apple TV stand-in for upstream's `SubtitleFonts` (composeApp `SubtitleFonts.kt`, excluded here: it builds a Compose
 * `FontFamily`). Apple TV has no custom subtitle-font import, so no font id was ever migrated on this device: a saved
 * id is already current. `PlayerSettingsRepository` only asks for [currentId].
 */
internal object SubtitleFonts {
    fun currentId(id: String): String = id
}
