package com.nuvio.app.core.contracts

/** One programme from the device's stored guide, in neutral terms. */
data class GuideAiringRow(
    val channelContentId: String,
    val title: String,
    val startMs: Long,
    val endMs: Long,
)

/**
 * Firewall port for the day-2 "what's on your channels" notification (DR-57): the stored guide for a few live
 * channels over a time window. The fork (IPTV) owns the guide; notifications only see neutral rows. Local reads
 * only, never the network: the answer is planned while the app is open and an empty answer means "nothing to say".
 * No-op default (no rows) when IPTV is absent.
 */
interface DayTwoGuideProvider {
    suspend fun airings(channelContentIds: List<String>, fromMs: Long, toMs: Long): List<GuideAiringRow>
}

object DayTwoGuideAccess {
    private val noOp = object : DayTwoGuideProvider {
        override suspend fun airings(channelContentIds: List<String>, fromMs: Long, toMs: Long): List<GuideAiringRow> =
            emptyList()
    }
    private var provider: DayTwoGuideProvider? = null

    fun register(p: DayTwoGuideProvider) {
        provider = p
    }

    fun current(): DayTwoGuideProvider = provider ?: noOp

    fun resetForTest() {
        provider = null
    }
}
