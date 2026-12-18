package com.nuvio.app.core.diagnostics

import com.nuvio.app.core.diag.NativePlayerBlackBoxPolicy
import io.sentry.Hint
import io.sentry.SentryEvent
import io.sentry.protocol.Mechanism
import io.sentry.protocol.SentryException
import java.io.File
import java.nio.file.Files
import java.util.Date
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * TUVORA-ANDROID-TV-R: the next launch's tombstone event carries the crashed run's black box. Twin of NuvioTV's
 * JUnit `NativePlayerBlackBoxEventProcessorTest` (kotlin.test order here: expected, actual, message).
 */
class NativePlayerBlackBoxEventProcessorTest {
    private val dir: File = Files.createTempDirectory("nbb").toFile()
    private val crashAtMs = 1_700_000_120_000L

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun box(writtenAtMs: Long): File = File(dir, "box.txt").apply {
        writeText(
            NativePlayerBlackBoxPolicy.serialize(
                writtenAtMs,
                listOf(
                    NativePlayerBlackBoxPolicy.Entry("vd:error Error while decoding frame!", 2),
                    NativePlayerBlackBoxPolicy.Entry("ffmpeg:fatal assert libavcodec/hevc_refs.c:97"),
                ),
            ),
        )
    }

    private fun event(mechanismType: String?): SentryEvent = SentryEvent().apply {
        timestamp = Date(crashAtMs)
        exceptions = listOf(
            SentryException().apply {
                type = "SIGABRT"
                mechanism = mechanismType?.let { t -> Mechanism().apply { type = t } }
            },
        )
    }

    @Test
    fun `a tombstone event gets the black box and the file is deleted`() {
        val file = box(crashAtMs - 5_000)
        val processed = NativePlayerBlackBoxEventProcessor { file }.process(event("Tombstone"), Hint())

        @Suppress("UNCHECKED_CAST")
        val context = processed.contexts[NativePlayerBlackBoxEventProcessor.CONTEXT_LOG] as Map<String, Any>
        assertEquals(
            listOf("vd:error Error while decoding frame! (x2)", "ffmpeg:fatal assert libavcodec/hevc_refs.c:97"),
            context["lines"],
            "lines",
        )
        assertEquals(5_000L, context["age_ms"], "age")
        assertFalse(file.exists(), "reported once")
    }

    @Test
    fun `a merged tombstone event gets the black box too`() {
        val file = box(crashAtMs - 1_000)
        val processed = NativePlayerBlackBoxEventProcessor { file }.process(event("TombstoneMerged"), Hint())
        assertTrue(processed.contexts.containsKey(NativePlayerBlackBoxEventProcessor.CONTEXT_LOG), "attached")
    }

    @Test
    fun `a Java exception never gets the black box and leaves the file`() {
        val file = box(crashAtMs - 5_000)
        val processed = NativePlayerBlackBoxEventProcessor { file }.process(event("UncaughtExceptionHandler"), Hint())
        assertNull(processed.contexts[NativePlayerBlackBoxEventProcessor.CONTEXT_LOG], "not attached")
        assertTrue(file.exists(), "kept for its own crash")
    }

    @Test
    fun `a box written long before the crash is not attached`() {
        val file = box(crashAtMs - 10 * 60_000)
        val processed = NativePlayerBlackBoxEventProcessor { file }.process(event("Tombstone"), Hint())
        assertNull(processed.contexts[NativePlayerBlackBoxEventProcessor.CONTEXT_LOG], "stale box")
    }

    @Test
    fun `no file means the event passes untouched`() {
        val processed = NativePlayerBlackBoxEventProcessor { File(dir, "missing.txt") }.process(event("Tombstone"), Hint())
        assertNull(processed.contexts[NativePlayerBlackBoxEventProcessor.CONTEXT_LOG], "nothing attached")
    }
}
