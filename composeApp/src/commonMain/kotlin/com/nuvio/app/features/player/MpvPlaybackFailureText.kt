package com.nuvio.app.features.player

import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.player_error_source_invalid_content
import nuvio.composeapp.generated.resources.player_error_stream_unavailable
import nuvio.composeapp.generated.resources.player_error_unsupported_format
import org.jetbrains.compose.resources.getString

// Ported from NuvioTV (PlayerRuntimeControllerErrorRecovery.kt and PlayerRuntimeControllerMpvEvents.kt) so every
// app words mpv failures the same way. Moved from androidMain so iPhone and iPad read it too.

/** The reason shown above an mpv error that carries no HTTP status. */
internal suspend fun mpvNonHttpExplanationText(fileError: String?, logLine: String?): String =
    mpvNonHttpExplanationText(mpvNonHttpExplanationKind(fileError, logLine))

internal suspend fun mpvNonHttpExplanationText(kind: MpvNonHttpExplanationKind): String {
    val raw = when (kind) {
        MpvNonHttpExplanationKind.InvalidContent ->
            getString(Res.string.player_error_source_invalid_content, "")
        MpvNonHttpExplanationKind.UnsupportedFormat ->
            getString(Res.string.player_error_unsupported_format, "")
        MpvNonHttpExplanationKind.OpenFailed ->
            getString(Res.string.player_error_stream_unavailable)
    }
    return raw.trim().removeSuffix("[]").trim()
}
