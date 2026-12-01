package com.nuvio.app.features.addons

import com.nuvio.app.core.network.API_RESPONSE_MAX_BYTES
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class AddonHttpTextLimitTest {

    /**
     * Fork behaviour (kept over upstream's truncate-with-marker): an oversized text body is refused
     * with [ResponseTooLargeException] instead of handing callers a cut-off JSON document that
     * would parse as garbage or as "empty". Same 16 MB cap as upstream's API_RESPONSE_MAX_BYTES.
     */
    @Test
    fun text_responses_above_the_limit_are_refused_instead_of_buffered_whole() {
        assertEquals(API_RESPONSE_MAX_BYTES, MaxTextResponseBytes)
        val oversizedBody = "a".repeat(API_RESPONSE_MAX_BYTES + 4_096)

        MockWebServer().use { server ->
            server.enqueue(
                MockResponse()
                    .setHeader("Content-Type", "application/json")
                    .setBody(oversizedBody),
            )

            assertFailsWith<ResponseTooLargeException> {
                runBlocking { httpGetText(server.url("/manifest.json").toString()) }
            }
        }
    }

    @Test
    fun responses_below_the_limit_are_returned_unchanged() {
        val manifest = """{"id":"demo.addon","name":"Demo"}"""

        MockWebServer().use { server ->
            server.enqueue(
                MockResponse()
                    .setHeader("Content-Type", "application/json")
                    .setBody(manifest),
            )

            assertEquals(manifest, runBlocking { httpGetText(server.url("/manifest.json").toString()) })
        }
    }
}
