package com.nuvio.app.core.sources

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** B331: an engine built while sign-in was loading must not keep serving a local-only session. */
class DeviceSourceEngineKeyTest {
    @Test
    fun `a guest becoming local only gets a fresh engine`() {
        val storage = DeviceSourceEngineKey.storage("https://db.example", null)
        assertNotEquals(DeviceSourceEngineKey.cache(storage, localOnly = false), DeviceSourceEngineKey.cache(storage, localOnly = true), "mode is part of the cache key")
    }

    @Test
    fun `saved choices stay where they were`() {
        assertEquals("device-sources:https://db.example:guest", DeviceSourceEngineKey.storage("https://db.example", null), "guest storage key unchanged")
        assertEquals("device-sources:https://db.example:u1", DeviceSourceEngineKey.storage("https://db.example", "u1"), "user storage key unchanged")
    }

    @Test
    fun `the same state keeps the same engine`() {
        val storage = DeviceSourceEngineKey.storage("https://db.example", "u1")
        assertEquals(DeviceSourceEngineKey.cache(storage, false), DeviceSourceEngineKey.cache(storage, false), "no rebuild without a change")
    }
}
