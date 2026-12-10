package com.nuvio.app.features.iptv

import com.nuvio.app.features.iptv.IptvLiveSearchSourcePolicy.Source
import com.nuvio.app.features.iptv.match.IptvSourceCategoryPolicy
import kotlin.test.Test
import kotlin.test.assertEquals

/** Live search reads each playlist's stored lineup, a few matching rows at a time (mirrors NuvioTV's test). */
class IptvLiveSearchSourcePolicyTest {

    @Test
    fun `each source type reads its own stored lineup`() {
        assertEquals(Source.M3U_CONTENT_DB, IptvLiveSearchSourcePolicy.decide(SOURCE_TYPE_M3U_URL, xtreamLiveIndexBuiltAt = null), "M3U url")
        assertEquals(Source.M3U_CONTENT_DB, IptvLiveSearchSourcePolicy.decide(SOURCE_TYPE_M3U_FILE, xtreamLiveIndexBuiltAt = null), "M3U file")
        assertEquals(Source.STALKER_CONTENT_DB, IptvLiveSearchSourcePolicy.decide(SOURCE_TYPE_STALKER, xtreamLiveIndexBuiltAt = null), "Stalker")
        assertEquals(Source.XTREAM_INDEX, IptvLiveSearchSourcePolicy.decide(SOURCE_TYPE_XTREAM, xtreamLiveIndexBuiltAt = 5L), "Xtream with a built index")
    }

    @Test
    fun `an Xtream playlist without a live index waits for it and never falls back to the whole lineup`() {
        assertEquals(Source.XTREAM_INDEX_PENDING, IptvLiveSearchSourcePolicy.decide(SOURCE_TYPE_XTREAM, xtreamLiveIndexBuiltAt = null), "never built")
        assertEquals(Source.XTREAM_INDEX_PENDING, IptvLiveSearchSourcePolicy.decide(SOURCE_TYPE_XTREAM, xtreamLiveIndexBuiltAt = 0L), "a zero stamp is no index")
    }

    @Test
    fun `the probe is the longest normalized word`() {
        assertEquals("sports", IptvLiveSearchSourcePolicy.probe("Sky Sports"))
        assertEquals("bbc", IptvLiveSearchSourcePolicy.probe("  UK | BBC  "))
        assertEquals("++", IptvLiveSearchSourcePolicy.probe(" ++ "), "a punctuation-only query falls back to itself")
    }

    @Test
    fun `a probe reads a bounded window never smaller than the filtered scan`() {
        assertEquals(IptvSourceCategoryPolicy.FILTERED_SCAN_LIMIT, IptvLiveSearchSourcePolicy.scanLimit(30), "global search cap widened")
        assertEquals(5_000, IptvLiveSearchSourcePolicy.scanLimit(5_000), "a wider category window is kept")
    }
}
