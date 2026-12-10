package com.nuvio.app.features.assistant.connection.api

/** How a device got its ChatGPT connection: the `assistant_connected.method` vocabulary. */
enum class ConnectMethod(val key: String) {
    /** This device's own browser sign-in. */
    SignIn("sign_in"),

    /** A TV took a record a phone or Desktop signed in for it ("Connect a TV"). */
    TvPairing("tv_pairing"),
}

/**
 * `assistant_connected` {platform, method} (12-10): sent each time a device stores a ChatGPT connection, so the
 * number of connected plans can be counted per platform. Enumerations only: never the email, account, client id or
 * a token, and there is no parameter that could carry one. The phone's or Desktop's "Connect a TV" signer run is not
 * this event: the TV sends its own when it takes the record.
 */
object AssistantConnectedTelemetry {
    const val EVENT = "assistant_connected"

    fun props(platform: String, method: ConnectMethod): Map<String, Any> = mapOf("platform" to platform, "method" to method.key)

    /** The connection's `onConnected` for [platform]: [emit] is `TelemetryAccess::emit`. Never throws into a sign-in. */
    fun reporter(platform: String, emit: (String, Map<String, Any>) -> Unit): (ConnectMethod) -> Unit = { method ->
        runCatching { emit(EVENT, props(platform, method)) }
    }
}
