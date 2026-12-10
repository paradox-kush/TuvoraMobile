package com.nuvio.app.features.livetv

/**
 * F2: automatic backup failover. When the source being watched ends in a TERMINAL failure — it failed to open after
 * the open retries, or the freeze/reconnect ladder ([com.nuvio.app.core.analytics.LivePlaybackRecoveryPolicy]) gave up
 * — the player switches to the next copy of the same channel ([com.nuvio.app.features.iptv.DuplicateChannelGrouping])
 * instead of showing the error, and says which source is now playing.
 *
 * It never fires on a first hiccup: the existing ladders (one automatic re-resolve, open retries, reconnects) run in
 * full on every source first. Rules:
 * - never during a replay (the dialect walk owns replay failure) and never offline (every source would fail the same
 *   way: the pill says "No network connection" instead);
 * - each copy is tried at most once per tune, and at most [MAX_SWITCHES] switches per tune — a channel whose every
 *   copy is dead ends in the ordinary error + Retry, never a loop;
 * - copies on ANOTHER playlist go first (a different provider is the likelier to work);
 * - a failure that blames the whole playlist ([Input.playlistWide]: connection cap, provider down/unreachable, the
 *   provider's firewall) skips the other copies on that same playlist — they would meet the same wall, and on a
 *   one-connection line each try costs the viewer time.
 *
 * Pure; the screen owns the per-tune state through [SourceFailoverSession].
 */
object SourceFailoverPolicy {

    const val MAX_SWITCHES = 3

    data class Source(
        val contentId: String,
        /** The playlist the copy belongs to (null = unknown: treated as its own playlist). */
        val playlistId: String?,
        /** The playlist's name as the viewer knows it, for "Playing from …". */
        val playlistName: String,
        /** The copy's own channel name ("BBC One FHD"). */
        val channelName: String = "",
    )

    data class Input(
        /** Every copy of the channel, the primary first. */
        val sources: List<Source>,
        val failedContentId: String,
        val tried: Set<String>,
        val switches: Int,
        val offline: Boolean = false,
        val replay: Boolean = false,
        val playlistWide: Boolean = false,
    )

    sealed class Decision {
        data class SwitchTo(val source: Source) : Decision()

        /** Nothing left to try: show the ordinary error + Retry. */
        data object ShowError : Decision()
    }

    /** Failure reasons that blame the playlist (its server, line or firewall), not the one channel. */
    internal fun isPlaylistWide(reason: LiveTvFailureReasonPolicy.Reason): Boolean = when (reason) {
        LiveTvFailureReasonPolicy.Reason.TOO_MANY_CONNECTIONS,
        LiveTvFailureReasonPolicy.Reason.PROVIDER_DOWN,
        LiveTvFailureReasonPolicy.Reason.PROVIDER_FIREWALL,
        LiveTvFailureReasonPolicy.Reason.NETWORK,
        -> true
        else -> false
    }

    /** The copies still worth trying after [Input.failedContentId] failed, best first. */
    fun remaining(input: Input): List<Source> {
        val failed = input.sources.firstOrNull { it.contentId == input.failedContentId }
        val failedPlaylist = failed?.playlistId
        val open = input.sources.filter { it.contentId != input.failedContentId && it.contentId !in input.tried }
            .filterNot { input.playlistWide && failedPlaylist != null && it.playlistId == failedPlaylist }
        val (otherPlaylist, samePlaylist) = open.partition { failedPlaylist == null || it.playlistId != failedPlaylist }
        return otherPlaylist + samePlaylist
    }

    /**
     * The backup to name on screen ("Backup · <playlist>"): none while the screen shows a failure, so the error and its
     * Retry own the screen and a dead backup never reads as "playing from" (TuvoraTV#70 port).
     */
    fun backupNotice(backup: Source?, failing: Boolean): Source? = if (failing) null else backup

    fun next(input: Input): Decision {
        if (input.replay || input.offline) return Decision.ShowError
        if (input.switches >= MAX_SWITCHES) return Decision.ShowError
        val best = remaining(input).firstOrNull() ?: return Decision.ShowError
        return Decision.SwitchTo(best)
    }
}

/**
 * The per-tune failover state for one channel: its copies, which were tried, how many switches. A tune the VIEWER
 * makes (a zap, a pick from the sources list, Retry) starts a new session; a failover switch continues it.
 */
class SourceFailoverSession {
    var sources: List<SourceFailoverPolicy.Source> = emptyList()
        private set

    /** The copy the viewer tuned (a zap or a pick from the sources list). */
    var pickedContentId: String? = null
        private set
    private val tried = LinkedHashSet<String>()
    private var switches = 0
    /** The screen attempt whose terminal failure was already acted on (see [onTerminalFailure]'s `attempt`). */
    private var handledAttempt: Int? = null

    /** A tune the viewer made: [contentId] is what they picked; [sources] are its copies (primary first). */
    fun start(contentId: String, sources: List<SourceFailoverPolicy.Source>) {
        pickedContentId = contentId
        this.sources = sources
        tried.clear()
        tried += contentId
        switches = 0
        handledAttempt = null
    }

    /** Copies resolved later (the cross-playlist lookup) join the session without resetting what was tried. */
    fun addSources(more: List<SourceFailoverPolicy.Source>) {
        val known = sources.mapTo(HashSet()) { it.contentId }
        sources = sources + more.filter { known.add(it.contentId) }
    }

    /**
     * [failedContentId] ended in a terminal failure: the source to switch to, or null for the error + Retry.
     *
     * [attempt] names the screen's open attempt that failed. The same attempt seen again (an effect relaunched while
     * its failure flag stayed up) is not a new failure: it answers null and burns no copy. The screen keys its failover
     * on the attempt too, so a backup that fails at once — its flag never clearing between tries — still moves on.
     */
    fun onTerminalFailure(
        failedContentId: String,
        offline: Boolean,
        replay: Boolean,
        playlistWide: Boolean,
        attempt: Int? = null,
    ): SourceFailoverPolicy.Source? {
        if (attempt != null) {
            if (attempt == handledAttempt) return null
            handledAttempt = attempt
        }
        val decision = SourceFailoverPolicy.next(
            SourceFailoverPolicy.Input(
                sources = sources, failedContentId = failedContentId, tried = tried, switches = switches,
                offline = offline, replay = replay, playlistWide = playlistWide,
            ),
        )
        tried += failedContentId
        val target = (decision as? SourceFailoverPolicy.Decision.SwitchTo)?.source ?: return null
        tried += target.contentId
        switches++
        return target
    }

    /** The source on screen when it is NOT the one the viewer picked (shown as "Backup: …"); null otherwise. */
    fun backupShown(playingContentId: String): SourceFailoverPolicy.Source? =
        if (switches > 0 && playingContentId != pickedContentId) sources.firstOrNull { it.contentId == playingContentId } else null
}
