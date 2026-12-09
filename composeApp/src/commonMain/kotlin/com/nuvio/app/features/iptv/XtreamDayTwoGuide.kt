package com.nuvio.app.features.iptv

import com.nuvio.app.core.contracts.DayTwoGuideProvider
import com.nuvio.app.core.contracts.GuideAiringRow
import com.nuvio.app.features.iptv.epg.XmltvClient

/**
 * Fork-side [DayTwoGuideProvider] (DR-57): the stored guide for the channels a new install watched on day one. Reads
 * the local guide only (the same key the guide screens use: manual pick, the ingest's match, then the provider id),
 * never the network. A channel with no stored guide, or a playlist that is gone, contributes nothing.
 */
internal object XtreamDayTwoGuide : DayTwoGuideProvider {
    override suspend fun airings(channelContentIds: List<String>, fromMs: Long, toMs: Long): List<GuideAiringRow> {
        val accounts = XtreamRepository.uiState.value.accounts
        return channelContentIds.distinct().flatMap { contentId ->
            val parsed = XtreamItemRegistry.parseId(contentId)
            val streamId = parsed?.takeIf { it.kind == XtreamKind.LIVE }?.id?.toIntOrNull()
            val account = parsed?.let { p -> accounts.firstOrNull { it.id == p.accountId } }
            if (streamId == null || account == null) {
                emptyList()
            } else {
                runCatching { XmltvClient.storedWindow(account, streamId, fromMs, toMs) }
                    .getOrDefault(emptyList())
                    .map { GuideAiringRow(contentId, it.title, it.startMs, it.endMs) }
            }
        }
    }
}
