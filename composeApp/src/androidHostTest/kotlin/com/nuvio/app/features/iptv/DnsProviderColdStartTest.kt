package com.nuvio.app.features.iptv

import android.app.Application
import android.content.Context
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

/**
 * A recording alarm can cold-start the app before anything has read the playlists. The DNS lookup that
 * recordings and playback share must still see the playlist's choice (RED before: "system").
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DnsProviderColdStartTest {

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        context.getSharedPreferences("nuvio_iptv", Context.MODE_PRIVATE).edit().clear().commit()
        XtreamAccountStorage.initialize(context)
        val account = XtreamAccount(
            id = "doh-only", name = "DoH only", baseUrl = "http://panel.example.com",
            username = "u", password = "p", dnsProvider = "cloudflare",
        )
        XtreamAccountStorage.saveAccountsJson(1, Json.encodeToString(listOf(account)))
        XtreamRepository.unloadForTest()
    }

    @After
    fun tearDown() {
        XtreamRepository.unloadForTest()
    }

    @Test
    fun aColdStartLookupReadsThePlaylistsDnsChoice() {
        assertEquals("cloudflare", XtreamItemRegistry.dnsProviderFor(XtreamItemRegistry.liveId("doh-only", 7)), "cold start lost the playlist's DNS")
    }

    @Test
    fun anUnknownPlaylistStillReadsAsSystem() {
        assertEquals("system", XtreamItemRegistry.dnsProviderFor(XtreamItemRegistry.liveId("gone", 7)))
    }
}
