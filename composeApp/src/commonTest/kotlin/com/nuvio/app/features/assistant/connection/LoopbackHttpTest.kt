package com.nuvio.app.features.assistant.connection

import com.nuvio.app.features.assistant.connection.internal.LoopbackHttp
import com.nuvio.app.features.assistant.connection.internal.LoopbackHttp.Decision
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LoopbackHttpTest {
    @Test
    fun `the callback path returns its query and a 200 page`() {
        val d = LoopbackHttp.decide("GET /auth/callback?code=abc%2Fdef&state=s+t&state=ignored HTTP/1.1")
        assertEquals(Decision.Callback(mapOf("code" to "abc/def", "state" to "s t")), d)
        val response = LoopbackHttp.responseBytes(d).decodeToString()
        assertTrue(response.startsWith("HTTP/1.1 200 OK"), response)
        assertTrue("You can close this tab" in response)
    }

    @Test
    fun `any other path or method is a 404 and the listener keeps waiting`() {
        assertEquals(Decision.NotFound, LoopbackHttp.decide("GET /favicon.ico HTTP/1.1"))
        assertEquals(Decision.NotFound, LoopbackHttp.decide("POST /auth/callback?code=x HTTP/1.1"))
        assertEquals(Decision.NotFound, LoopbackHttp.decide(""))
        assertTrue(LoopbackHttp.responseBytes(Decision.NotFound).decodeToString().startsWith("HTTP/1.1 404"))
    }

    @Test
    fun `an error callback still reaches the validator and malformed escapes stay literal`() {
        val d = LoopbackHttp.decide("GET /auth/callback?error=access_denied&x=100%zz HTTP/1.1") as Decision.Callback
        assertEquals("access_denied", d.query["error"])
        assertEquals("100%zz", d.query["x"])
    }

    @Test
    fun `non ASCII text decodes as UTF-8`() {
        assertEquals("café", LoopbackHttp.percentDecode("caf%C3%A9"))
    }
}
