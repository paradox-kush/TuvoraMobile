package com.nuvio.app.features.streams

import com.nuvio.app.features.servers.ServerStreams

/**
 * Whether a stream may be handed to an external player ("Open in", Infuse-style callbacks). A media-server stream plays
 * from a per-session URL (a transcode session, a play session id, a token in the query) that only this app's player and
 * progress reporting understand, so it never leaves the app. A ClearKey stream (upstream `behaviorHints.clearKeys`)
 * stays too: an external player cannot be handed the keys. Pure; the same rule as TV's ExternalPlayerAvailability.
 */
internal object ExternalPlayerAvailability {
    /** A listed or prepared stream. */
    fun canHandOff(stream: StreamItem?): Boolean =
        stream != null && stream.serverTarget == null && stream.behaviorHints.clearKeys == null

    /** The stream currently playing, known only by its provider group id. */
    fun canHandOffProvider(providerAddonId: String?): Boolean = !ServerStreams.isServerSourceId(providerAddonId)

    /**
     * "Open in external player" from INSIDE the player, for the stream it is playing. An IPTV link (the direct lane,
     * Stalker included: [ownSourceContent]; the TMDB-matched "xtream-match:" lane: [ownSourceProvider]) is single-use
     * or short-lived and this player already spent it, so the external player would be handed a dead link. The stream
     * list mints a fresh link per open, so [canHandOff] there is unaffected.
     */
    fun canHandOffPlaying(providerAddonId: String?, ownSourceContent: Boolean, ownSourceProvider: Boolean): Boolean =
        canHandOffProvider(providerAddonId) && !ownSourceContent && !ownSourceProvider

    /**
     * Whether [stream] should be routed to the external player: the user's setting (or an explicit "open externally")
     * AND the stream may leave the app AND nothing forced the internal player.
     */
    fun routeExternally(
        stream: StreamItem,
        externalPlaybackReady: Boolean,
        forceExternal: Boolean = false,
        forceInternal: Boolean = false,
    ): Boolean = !forceInternal && canHandOff(stream) && (forceExternal || externalPlaybackReady)
}
