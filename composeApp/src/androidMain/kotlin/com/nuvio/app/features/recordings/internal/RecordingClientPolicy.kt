package com.nuvio.app.features.recordings.internal

import okhttp3.OkHttpClient

/**
 * Which HTTP client a recording uses. Pure: the playlist lookup and the DoH client builder are passed in
 * (the app wires `XtreamItemRegistry.dnsProviderFor` + `PlaylistDns.clientFor`, the pair live playback uses).
 * A recording whose playlist is gone or on System DNS (`dohClientFor` returns null) keeps [base] unchanged.
 */
internal object RecordingClientPolicy {
    fun pick(
        channelKey: String?,
        base: OkHttpClient,
        providerFor: (String) -> String?,
        dohClientFor: (provider: String?, base: OkHttpClient) -> OkHttpClient?,
    ): OkHttpClient {
        val provider = channelKey?.let(providerFor) ?: return base
        return dohClientFor(provider, base) ?: base
    }
}
