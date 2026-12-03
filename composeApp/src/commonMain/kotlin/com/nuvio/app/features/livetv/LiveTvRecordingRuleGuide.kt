package com.nuvio.app.features.livetv

import com.nuvio.app.features.iptv.CatchUpEpgRepository
import com.nuvio.app.features.iptv.SOURCE_TYPE_M3U_FILE
import com.nuvio.app.features.iptv.SOURCE_TYPE_M3U_URL
import com.nuvio.app.features.iptv.XtreamAccount
import com.nuvio.app.features.iptv.XtreamItemRegistry
import com.nuvio.app.features.iptv.XtreamKind
import com.nuvio.app.features.iptv.XtreamProgram
import com.nuvio.app.features.iptv.XtreamRepository
import com.nuvio.app.features.iptv.content.IptvContentDb
import com.nuvio.app.features.iptv.epg.XmltvClient
import com.nuvio.app.features.recordings.api.ListingInfo
import com.nuvio.app.features.recordings.api.RecordingChannel
import com.nuvio.app.features.recordings.api.RecordingRuleGuide
import com.nuvio.app.features.recordings.api.RuleGuideHit
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

/**
 * The stored guide as recording rules read it ([RecordingRuleGuide]). Local reads only: the guide's own ingest
 * decides when it fetches, and its "guide data changed" generation is the event rules are evaluated on.
 *
 * Unlike the grid's reads, a failure here THROWS (never `emptyList()`): a rule evaluated over an unreadable store
 * must say so rather than look satisfied.
 */
object LiveTvRecordingRuleGuide : RecordingRuleGuide {

    override val changes: Flow<Any> = LiveTvData.guideDataGeneration

    override suspend fun listings(channelKey: String, fromMs: Long, toMs: Long): List<ListingInfo> =
        withContext(Dispatchers.Default) {
            val (account, streamId) = accountFor(channelKey) ?: return@withContext emptyList()
            val isM3u = account.sourceType == SOURCE_TYPE_M3U_URL || account.sourceType == SOURCE_TYPE_M3U_FILE
            val rows = when (GuideHistorySource.forChannel(isM3u, hasCatchUp = false)) {
                GuideHistorySource.Source.STORED_XMLTV -> XmltvClient.storedWindow(account, streamId, fromMs, toMs)
                GuideHistorySource.Source.CATCHUP_TABLE -> CatchUpEpgRepository.window(account, streamId, fromMs, toMs)
            }
            rows.toListings()
        }

    override suspend fun search(tokens: List<String>, fromMs: Long, toMs: Long, limit: Int): List<RuleGuideHit> =
        withContext(Dispatchers.Default) {
            if (tokens.isEmpty()) return@withContext emptyList()
            XtreamRepository.ensureLoaded()
            val out = ArrayList<RuleGuideHit>()
            val seen = HashMap<String, LiveGuideChannel>()
            for (account in XtreamRepository.uiState.value.accounts.filter { it.availableOnDevice }) {
                if (out.size >= limit) break
                // The guide's own channel list: hidden categories and switched-off ones are already gone.
                val channels = LiveTvData.guideChannels(XtreamItemRegistry.liveId(account.id, 0))
                if (channels.isEmpty()) continue
                val bySid = channels.associateBy { it.streamId }
                // XMLTV rows carry the guide key; panel-keyed rows (catch-up table, Stalker bulk guide) carry the sid.
                val byKey = HashMap<String, MutableList<LiveGuideChannel>>()
                for ((sid, key) in XmltvClient.guideKeysBySid(account)) {
                    bySid[sid]?.let { byKey.getOrPut(key) { ArrayList() }.add(it) }
                }
                for (ch in channels) byKey.getOrPut(ch.streamId.toString()) { ArrayList() }.add(ch)
                val partitions = listOf(account.id, XmltvClient.partitionOf(account)).distinct()
                for (partition in partitions) {
                    val rows = IptvContentDb.epgTitleSearch(partition, tokens, fromMs, toMs, limit)
                    for (row in rows) {
                        for (ch in byKey[row.channelId].orEmpty()) {
                            seen[ch.contentId] = ch
                            out += RuleGuideHit(
                                channelKey = ch.contentId,
                                listing = ListingInfo(title = row.title, description = null, startMs = row.startMs, endMs = row.endMs),
                            )
                        }
                    }
                }
            }
            synchronized(lock) { lastSeen = seen }
            out.take(limit)
        }

    override suspend fun channel(channelKey: String): RecordingChannel? {
        val ch = synchronized(lock) { lastSeen[channelKey] } ?: return null
        return LiveTvData.recordingChannel(ch)
    }

    private val lock = SynchronizedObject()

    /** The channels the last [search] returned, so [channel] can snapshot one without loading the lineup again. */
    private var lastSeen: Map<String, LiveGuideChannel> = emptyMap()

    private fun accountFor(contentId: String): Pair<XtreamAccount, Int>? {
        val parsed = XtreamItemRegistry.parseId(contentId) ?: return null
        if (parsed.kind != XtreamKind.LIVE) return null
        val streamId = parsed.id.toIntOrNull() ?: return null
        val account = XtreamRepository.uiState.value.accounts.firstOrNull { it.id == parsed.accountId } ?: return null
        return account to streamId
    }

    private fun List<XtreamProgram>.toListings(): List<ListingInfo> =
        distinctBy { it.startMs }.map {
            ListingInfo(title = it.title, description = it.description.takeIf { d -> d.isNotBlank() }, startMs = it.startMs, endMs = it.endMs)
        }
}
