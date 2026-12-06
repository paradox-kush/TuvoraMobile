package com.nuvio.app.features.iptv.stalker

import kotlin.test.Test
import kotlin.test.assertEquals

class StalkerIdentityDisclosureTest {
    private fun open(
        serial: String? = null, deviceId: String? = null, deviceId2: String? = null,
        mode: StalkerDeviceIdMode = StalkerDeviceIdMode.AUTOMATIC, send: Boolean = true,
        signature: String? = null, model: String? = null, hw: String? = null,
        user: String? = null, pass: String? = null,
    ) = StalkerIdentityDisclosure.startsOpen(serial, deviceId, deviceId2, mode, send, signature, model, hw, user, pass)

    @Test
    fun `a fresh form keeps Advanced closed`() {
        assertEquals(false, open(), "no identity values means collapsed")
        assertEquals(false, open(serial = "", deviceId = "  "), "blank values count as empty")
    }

    @Test
    fun `any saved identity value opens Advanced`() {
        assertEquals(true, open(serial = "S1"))
        assertEquals(true, open(deviceId = "d"))
        assertEquals(true, open(deviceId2 = "d2"))
        assertEquals(true, open(signature = "sig"))
        assertEquals(true, open(model = "MAG322"))
        assertEquals(true, open(hw = "1.7"))
        assertEquals(true, open(user = "u"))
        assertEquals(true, open(pass = "p"))
    }

    @Test
    fun `a non default device id choice or signature switch opens Advanced`() {
        assertEquals(true, open(mode = StalkerDeviceIdMode.BLANK))
        assertEquals(true, open(mode = StalkerDeviceIdMode.OMIT))
        assertEquals(true, open(send = false))
    }
}
