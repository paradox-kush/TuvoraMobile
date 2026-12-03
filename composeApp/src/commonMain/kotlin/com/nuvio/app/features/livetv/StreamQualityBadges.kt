package com.nuvio.app.features.livetv

import com.nuvio.app.features.iptv.IptvTransport
import com.nuvio.app.features.iptv.XtreamAccountStorage
import com.nuvio.app.features.iptv.XtreamItemRegistry
import com.nuvio.app.features.trakt.TraktPlatformClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * F61 / S3a — the one place the app reads and writes live-channel quality badges. Compose-free so Apple TV
 * (tvosCore) uses it as is: the player surfaces call [learner] / [record], the guide and the Sports channel
 * sheet read [badges], the channel menu calls [recheck].
 */
object StreamQualityBadges {
    val memory: StreamQualityMemory by lazy {
        StreamQualityMemory(
            load = { XtreamAccountStorage.loadStreamQualityJson() },
            save = { XtreamAccountStorage.saveStreamQualityJson(it) },
            nowMs = { TraktPlatformClock.nowEpochMs() },
        )
    }

    private val ledger = StreamQualityProbeLedger()

    /**
     * Outlives the menu that asked: the channel sheet closes the moment Recheck is tapped, and a scope tied to
     * it would cancel the read half-way. Main, because [memory] is written on the main thread.
     */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** Fire-and-report form of [recheck] for UI callers: [onOutcome] runs on Main (a toast). */
    fun requestRecheck(contentId: String, playingContentId: String?, onOutcome: suspend (RecheckOutcome) -> Unit) {
        scope.launch { onOutcome(recheck(contentId, playingContentId)) }
    }

    /** contentId -> badge. */
    val badges: StateFlow<Map<String, StreamQuality>> get() = memory.badges

    fun qualityOf(contentId: String): StreamQuality? = memory.qualityOf(contentId)

    /** A played observation, from a player surface's [StreamQualityTuneLearner]. */
    fun recordPlayed(contentId: String, quality: StreamQuality) = memory.record(contentId, quality, StreamQualitySource.PLAYED)

    /** The engine's report mapped to a badge (null when it does not know the size yet). */
    fun fromStreamInfo(width: Int?, height: Int?, fps: Float?): StreamQuality? = StreamQualityClassifier.classify(width, height, fps)

    sealed interface RecheckOutcome {
        /** The master playlist answered: the badge now shows [quality]. */
        data class Updated(val quality: StreamQuality) : RecheckOutcome

        /** No request was made (see [StreamQualityProbePolicy]); the badge updates when the channel next plays. */
        data class OnNextPlay(val refusal: StreamQualityProbePolicy.Refusal) : RecheckOutcome

        /** The playlist answered without a resolution, or did not answer in time. Nothing changed. */
        data object Unknown : RecheckOutcome
    }

    /**
     * The user's "Recheck quality" for one channel. Never throws; the caller shows the outcome (a toast) —
     * there is no spinner to wedge: the read is bounded by [RECHECK_DEADLINE_MS] and the outcome is terminal.
     */
    suspend fun recheck(contentId: String, playingContentId: String?): RecheckOutcome {
        val now = TraktPlatformClock.nowEpochMs()
        StreamQualityProbePolicy.beforeResolve(
            sourceType = LiveTvData.sourceTypeOf(contentId),
            isPlayingNow = playingContentId != null && playingContentId == contentId,
            lastChannelProbeAtMs = ledger.lastProbeAt(contentId),
            recentProbesAtMs = ledger.recent(now),
            nowMs = now,
        )?.let { return it.toOutcome() }

        // M3U only from here: the registry URL is local (no mint, no redirect probe).
        val url = runCatching {
            XtreamItemRegistry.liveStreamUrlFor(contentId) ?: XtreamItemRegistry.liveStreamUrlForAsync(contentId, false)
        }.getOrNull() ?: return RecheckOutcome.Unknown
        val decision = StreamQualityProbePolicy.forUrl(url, singleUseLink = false)
        if (decision is StreamQualityProbePolicy.Decision.LearnOnPlay) return decision.toOutcome()

        ledger.note(contentId, now)
        val headers = LiveTvData.withStreamUserAgent(contentId, emptyMap(), XtreamItemRegistry.liveRequestHeadersFor(contentId))
        val userAgent = headers.entries.firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }?.value
        val text = try {
            withTimeoutOrNull(RECHECK_DEADLINE_MS) {
                withContext(Dispatchers.Default) {
                    IptvTransport.current.readPrefix(
                        url = url,
                        userAgent = userAgent,
                        dnsProvider = XtreamItemRegistry.dnsProviderFor(contentId),
                        headers = headers.filterKeys { !it.equals("User-Agent", ignoreCase = true) },
                        maxBytes = StreamQualityProbePolicy.MAX_MANIFEST_BYTES,
                    )
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
        val quality = text?.let(StreamQualityClassifier::fromHlsMaster) ?: return RecheckOutcome.Unknown
        withContext(Dispatchers.Main) { memory.record(contentId, quality, StreamQualitySource.CHECKED) }
        return RecheckOutcome.Updated(quality)
    }

    private fun StreamQualityProbePolicy.Decision.toOutcome(): RecheckOutcome = when (this) {
        is StreamQualityProbePolicy.Decision.LearnOnPlay -> RecheckOutcome.OnNextPlay(refusal)
        StreamQualityProbePolicy.Decision.Probe -> RecheckOutcome.Unknown
    }

    const val RECHECK_DEADLINE_MS = 15_000L
}
