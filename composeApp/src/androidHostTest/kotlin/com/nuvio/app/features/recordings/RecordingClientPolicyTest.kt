package com.nuvio.app.features.recordings

import com.nuvio.app.features.recordings.internal.RecordingClientPolicy
import kotlin.test.Test
import kotlin.test.assertSame
import okhttp3.OkHttpClient

class RecordingClientPolicyTest {
    private val base = OkHttpClient()
    private val doh = OkHttpClient()
    private val providers = mapOf("cf" to "cloudflare", "sys" to "system")

    // Mirrors PlaylistDns.clientFor: System / unknown -> null.
    private fun pick(key: String?) = RecordingClientPolicy.pick(
        channelKey = key, base = base, providerFor = { providers[it] ?: "system" },
        dohClientFor = { provider, _ -> if (provider == "cloudflare") doh else null },
    )

    @Test fun `a Cloudflare playlist gets the DoH client`() = assertSame(doh, pick("cf"), "doh client")
    @Test fun `a System playlist gets the base client`() = assertSame(base, pick("sys"), "base client")
    @Test fun `a deleted playlist gets the base client`() = assertSame(base, pick("gone"), "base client")
    @Test fun `a recording with no channel gets the base client`() = assertSame(base, pick(null), "base client")
}
