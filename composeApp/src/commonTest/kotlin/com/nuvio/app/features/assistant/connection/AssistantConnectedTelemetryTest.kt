package com.nuvio.app.features.assistant.connection

import com.nuvio.app.core.telemetry.internal.SendDecision
import com.nuvio.app.core.telemetry.internal.TelemetrySendPolicy
import com.nuvio.app.features.assistant.connection.api.AssistantConnectedTelemetry
import com.nuvio.app.features.assistant.connection.api.ConnectMethod
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** `assistant_connected` (12-10): how many devices connected a ChatGPT plan, by platform and method. */
class AssistantConnectedTelemetryTest {
    @Test
    fun theEventCarriesOnlyThePlatformAndTheMethod() {
        assertEquals(mapOf("platform" to "ios", "method" to "sign_in"), AssistantConnectedTelemetry.props("ios", ConnectMethod.SignIn))
        assertEquals(mapOf("platform" to "apple_tv", "method" to "tv_pairing"), AssistantConnectedTelemetry.props("apple_tv", ConnectMethod.TvPairing))
    }

    @Test
    fun theReporterSendsTheEventAndSwallowsATelemetryFailure() {
        val sent = mutableListOf<Pair<String, Map<String, Any>>>()
        AssistantConnectedTelemetry.reporter("android") { e, p -> sent += e to p }(ConnectMethod.SignIn)
        assertEquals(listOf("assistant_connected" to mapOf<String, Any>("platform" to "android", "method" to "sign_in")), sent)
        AssistantConnectedTelemetry.reporter("android") { _, _ -> error("down") }(ConnectMethod.SignIn)
    }

    @Test
    fun theSendPolicyAlwaysSendsItWithoutATrail() {
        assertTrue(AssistantConnectedTelemetry.EVENT in TelemetrySendPolicy.explicitSendEvents)
        val props = AssistantConnectedTelemetry.props("desktop", ConnectMethod.SignIn)
        assertEquals(SendDecision.SEND, TelemetrySendPolicy.decide(AssistantConnectedTelemetry.EVENT, props))
        assertFalse(TelemetrySendPolicy.attachesTrail(AssistantConnectedTelemetry.EVENT, props))
    }
}
