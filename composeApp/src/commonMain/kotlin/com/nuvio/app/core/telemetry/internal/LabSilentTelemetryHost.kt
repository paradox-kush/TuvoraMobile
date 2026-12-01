package com.nuvio.app.core.telemetry.internal

/**
 * The host the service runs over when the QA lab flag is set ([com.nuvio.app.core.telemetry.api.TelemetryLabGate]):
 * every door to the network is shut — no capture, no exception, no flush, no super properties — and consent reads as
 * off, so the service also skips the work that only exists to be sent. Local facts (files, clock, memory, the QA
 * mirror's log lines) are delegated unchanged.
 */
internal class LabSilentTelemetryHost(private val inner: TelemetryHost) : TelemetryHost by inner {
    override fun consentEnabled(): Boolean = false
    override fun capture(event: String, props: Map<String, Any>, timestampMs: Long?) {}
    override fun captureException(error: Throwable, props: Map<String, Any>) {}
    override fun flush() {}
    override fun registerSuperProperties(props: Map<String, Any>) {}
}
