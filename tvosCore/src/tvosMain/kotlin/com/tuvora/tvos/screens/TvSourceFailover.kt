package com.tuvora.tvos.screens

import com.nuvio.app.features.livetv.LiveChannelCopy
import com.nuvio.app.features.livetv.LiveTvData
import com.nuvio.app.features.livetv.SourceFailoverSession
import com.tuvora.tvos.player.TvPlayerSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * F2 on Apple TV: the shared backup failover ([com.nuvio.app.features.livetv.SourceFailoverPolicy]) for the SwiftUI
 * player. The player tells it which live session is on screen ([onPlaying]); when that session ends in its terminal
 * error (TvPlayerSession's own open retries and reconnect ladder spent), [nextAfterFailure] opens the next copy of the
 * channel, or answers null to leave the error and Retry up. [backupPlaylist] names the playlist of a backup on screen.
 *
 * A session the failover opened continues the walk; any other live session is the viewer's tune and starts a new one.
 * Copies are read once per tune from the on-device lineups (LiveTvData.channelCopiesFor), never on a timer.
 */
object TvSourceFailover {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val walk = SourceFailoverSession()
    private var copies: List<LiveChannelCopy> = emptyList()
    private var copiesJob: Job? = null
    /** The session the last automatic switch opened; its arrival is not a viewer tune. */
    private var failoverSession: TvPlayerSession? = null
    /** The session whose terminal error was already acted on: a second error text on it is not a second failure. */
    private var handledFailure: TvPlayerSession? = null

    /** The live session now on screen (call on every session change). Replays and VOD are ignored. */
    fun onPlaying(session: TvPlayerSession) {
        if (!session.remintsLiveLink) return
        if (session === failoverSession) return
        failoverSession = null
        val contentId = session.launch.videoId ?: return
        val name = session.launch.title
        walk.start(contentId, emptyList())
        copies = emptyList()
        copiesJob?.cancel()
        copiesJob = scope.launch {
            val found = runCatching { LiveTvData.channelCopiesFor(contentId, name) }.getOrNull().orEmpty()
            if (walk.pickedContentId != contentId) return@launch
            copies = found
            walk.addSources(found.map { it.asFailoverSource() })
        }
    }

    /** [failed] ended in its terminal error: the next copy's session (already resolved), or null for the error + Retry. */
    suspend fun nextAfterFailure(failed: TvPlayerSession): TvPlayerSession? {
        if (!failed.remintsLiveLink) return null
        // F2 (TuvoraTV#70 port): one session's failure moves the walk once, so a changed error message never skips a copy.
        if (failed === handledFailure) return null
        handledFailure = failed
        val contentId = failed.launch.videoId ?: return null
        var failedId = contentId
        while (true) {
            val backup = walk.onTerminalFailure(
                failedContentId = failedId, offline = TvIptvBrowse.isOffline, replay = false, playlistWide = false,
            ) ?: return null
            val copy = copies.firstOrNull { it.contentId == backup.contentId }
            val next = TvIptvBrowse.playChannel(backup.contentId, failed.launch.title, copy?.logo ?: failed.launch.logo)
            if (next != null) {
                failoverSession = next
                return next
            }
            // No address for that copy: it fails too, and the walk moves on (still bounded by MAX_SWITCHES).
            failedId = backup.contentId
        }
    }

    /** The playlist of the backup copy [session] is playing after an automatic switch; null when it is the viewer's pick. */
    fun backupPlaylist(session: TvPlayerSession): String? {
        val contentId = session.launch.videoId ?: return null
        return walk.backupShown(contentId)?.playlistName?.takeIf { it.isNotBlank() }
    }
}
