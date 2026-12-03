package com.nuvio.app.features.iptv.stalker

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * F76 — a Stalker playlist can send device_id / device_id2 blank, or leave them out, for portals
 * that only accept the blank identity another STB app sends. Automatic must stay byte-for-byte what
 * we sent before: portals pin the first non-empty device id they see to the MAC.
 */
class StalkerDeviceIdPolicyTest {

    private val mac = "00:1A:79:58:B3:A6"
    private val derived = StalkerProtocol.deriveDeviceIdentity(mac)

    private fun params(mode: StalkerDeviceIdMode, sendSignature: Boolean = true, signature: String? = null) =
        StalkerDeviceIdPolicy.profileIdentityParams(derived, mode, sendSignature, signature)

    @Test
    fun `automatic sends the derived identity exactly as before`() {
        assertEquals(
            listOf("device_id" to derived.deviceId, "device_id2" to derived.deviceId2, "signature" to derived.signature),
            params(StalkerDeviceIdMode.AUTOMATIC),
        )
    }

    @Test
    fun `automatic with signature off still sends both device ids`() {
        assertEquals(
            listOf("device_id" to derived.deviceId, "device_id2" to derived.deviceId2),
            params(StalkerDeviceIdMode.AUTOMATIC, sendSignature = false),
        )
    }

    @Test
    fun `automatic honours typed device ids`() {
        val typed = StalkerProtocol.deriveDeviceIdentity(mac, deviceIdOverride = "DEV1", deviceId2Override = "DEV2")
        val out = StalkerDeviceIdPolicy.profileIdentityParams(typed, StalkerDeviceIdMode.AUTOMATIC, true, null).toMap()
        assertEquals("DEV1", out["device_id"])
        assertEquals("DEV2", out["device_id2"])
    }

    @Test
    fun `blank sends both device ids present and empty and blanks the derived signature`() {
        assertEquals(
            listOf("device_id" to "", "device_id2" to "", "signature" to ""),
            params(StalkerDeviceIdMode.BLANK),
        )
    }

    @Test
    fun `blank still sends a typed signature`() {
        assertEquals("SIG", params(StalkerDeviceIdMode.BLANK, signature = " SIG ").toMap()["signature"])
    }

    @Test
    fun `blank with signature off sends no signature`() {
        assertEquals(listOf("device_id" to "", "device_id2" to ""), params(StalkerDeviceIdMode.BLANK, sendSignature = false))
    }

    @Test
    fun `omit leaves the device ids and the derived signature out`() {
        assertEquals(emptyList(), params(StalkerDeviceIdMode.OMIT))
    }

    @Test
    fun `omit still sends a typed signature when signature is on`() {
        assertEquals(listOf("signature" to "SIG"), params(StalkerDeviceIdMode.OMIT, signature = "SIG"))
        assertEquals(emptyList(), params(StalkerDeviceIdMode.OMIT, sendSignature = false, signature = "SIG"))
    }

    @Test
    fun `unknown or missing wire values read as automatic`() {
        assertEquals(StalkerDeviceIdMode.AUTOMATIC, StalkerDeviceIdMode.fromWire(null))
        assertEquals(StalkerDeviceIdMode.AUTOMATIC, StalkerDeviceIdMode.fromWire(""))
        assertEquals(StalkerDeviceIdMode.AUTOMATIC, StalkerDeviceIdMode.fromWire("something-new"))
        assertEquals(StalkerDeviceIdMode.BLANK, StalkerDeviceIdMode.fromWire(" Blank "))
        assertEquals(StalkerDeviceIdMode.OMIT, StalkerDeviceIdMode.fromWire("omit"))
    }

    @Test
    fun `the typed device id fields only show for automatic`() {
        assertTrue(StalkerDeviceIdPolicy.showsDeviceIdFields(StalkerDeviceIdMode.AUTOMATIC))
        assertFalse(StalkerDeviceIdPolicy.showsDeviceIdFields(StalkerDeviceIdMode.BLANK))
        assertFalse(StalkerDeviceIdPolicy.showsDeviceIdFields(StalkerDeviceIdMode.OMIT))
        assertEquals(StalkerDeviceIdMode.entries.toList(), StalkerDeviceIdPolicy.CHOICES.map { it.first })
    }
}
