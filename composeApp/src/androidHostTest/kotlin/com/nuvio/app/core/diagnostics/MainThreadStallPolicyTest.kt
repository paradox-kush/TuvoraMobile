package com.nuvio.app.core.diagnostics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MainThreadStallPolicyTest {
    private val looperFrames = listOf(
        frame("android.os.MessageQueue", "next", "MessageQueue.java", 335),
        frame("android.os.Looper", "loopOnce", "Looper.java", 161),
        frame("android.os.Looper", "loop", "Looper.java", 288),
        frame("android.app.ActivityThread", "main", "ActivityThread.java", 7872),
    )

    private fun frame(cls: String, method: String, file: String?, line: Int) =
        StackTraceElement(cls, method, file, line)

    private fun stackAt(vararg top: StackTraceElement): Array<StackTraceElement> =
        (top.toList() + looperFrames).toTypedArray()

    private val fooBar = frame("com.nuvio.app.ui.Foo", "bar", "Foo.kt", 12)
    private val bazQux = frame("com.nuvio.app.ui.Baz", "qux", "Baz.kt", 40)
    private val sqlite = frame("android.database.sqlite.SQLiteConnection", "nativeExecute", null, -2)

    /** Starts a stall whose posted ack has been waiting since [since]; returns the policy. */
    private fun stalledPolicy(since: Long = 0L, now: Long = 1_000L): MainThreadStallPolicy {
        val policy = MainThreadStallPolicy()
        policy.onTick(nowMs = now, pendingSinceMs = since, lastAckMs = since, debuggerAttached = false)
        return policy
    }

    @Test
    fun aWaitBelowTheThresholdIsNotAStall() {
        val policy = MainThreadStallPolicy()

        val action = policy.onTick(nowMs = 900L, pendingSinceMs = 0L, lastAckMs = 0L, debuggerAttached = false)

        assertEquals(MainThreadStallPolicy.TickAction.NONE, action, "900 ms is a slow frame, not a stall")
    }

    @Test
    fun aStallStartsAtTheThresholdWithASampleAndAScopeWrite() {
        val policy = MainThreadStallPolicy()

        val action = policy.onTick(nowMs = 1_000L, pendingSinceMs = 0L, lastAckMs = 0L, debuggerAttached = false)

        assertTrue(action.sample, "the first stalled tick must sample the main thread")
        assertTrue(action.writeScope, "the stall must reach disk before the process can be killed")
        assertNull(action.recovery, "nothing has recovered yet")
    }

    @Test
    fun scopeWritesAreThrottledWhileEveryTickSamples() {
        val policy = MainThreadStallPolicy()
        val actions = (2..6).map { tick ->
            val now = tick * 500L
            policy.onTick(nowMs = now, pendingSinceMs = 0L, lastAckMs = 0L, debuggerAttached = false)
                .also { if (it.sample) policy.recordSample(stackAt(fooBar)) }
        }

        assertEquals(listOf(true, true, true, true, true), actions.map { it.sample }, "every stalled tick samples")
        assertEquals(
            listOf(true, false, false, false, true),
            actions.map { it.writeScope },
            "scope is written at stall start and then once per 2 s",
        )
    }

    @Test
    fun aLongStallThatRecoversLeavesABreadcrumbNamingTheHotAppFrameAndClearsTheScope() {
        val policy = stalledPolicy()
        policy.recordSample(stackAt(fooBar))
        policy.onTick(nowMs = 3_000L, pendingSinceMs = 0L, lastAckMs = 0L, debuggerAttached = false)
        policy.recordSample(stackAt(fooBar))

        val action = policy.onTick(nowMs = 4_500L, pendingSinceMs = null, lastAckMs = 4_200L, debuggerAttached = false)

        val recovery = assertNotNull(action.recovery, "an ack after a stall is a recovery")
        assertEquals(
            "main thread blocked 4200 ms at com.nuvio.app.ui.Foo.bar(Foo.kt:12)",
            recovery.breadcrumb,
            "the breadcrumb measures post-to-ack and names the hottest app frame",
        )
        assertTrue(recovery.clearScope, "a written stall context must be cleared once the main thread is back")
        assertFalse(action.sample, "recovery is not a sampling tick")
    }

    @Test
    fun aShortStallThatRecoversClearsTheScopeWithoutABreadcrumb() {
        val policy = stalledPolicy(now = 1_500L)
        policy.recordSample(stackAt(fooBar))

        val action = policy.onTick(nowMs = 2_000L, pendingSinceMs = null, lastAckMs = 1_600L, debuggerAttached = false)
        val recovery = assertNotNull(action.recovery, "an ack after a stall is a recovery")

        assertNull(recovery.breadcrumb, "a 1.6 s stall is below the breadcrumb bar")
        assertTrue(recovery.clearScope, "the stall context was written so it must be cleared")
    }

    @Test
    fun anAckWithNoStallInProgressDoesNothing() {
        val policy = MainThreadStallPolicy()

        val action = policy.onTick(nowMs = 500L, pendingSinceMs = null, lastAckMs = 10L, debuggerAttached = false)

        assertEquals(MainThreadStallPolicy.TickAction.NONE, action, "a healthy main thread costs nothing")
    }

    @Test
    fun aDebuggerPauseIsNeverSampledAndAbandonsAStallWithoutABreadcrumb() {
        val fresh = MainThreadStallPolicy()
        assertEquals(
            MainThreadStallPolicy.TickAction.NONE,
            fresh.onTick(nowMs = 5_000L, pendingSinceMs = 0L, lastAckMs = 0L, debuggerAttached = true),
            "a breakpoint pause is not a stall",
        )

        val stalled = stalledPolicy()
        stalled.recordSample(stackAt(fooBar))
        val action = stalled.onTick(nowMs = 6_000L, pendingSinceMs = 0L, lastAckMs = 0L, debuggerAttached = true)
        val recovery = assertNotNull(action.recovery, "attaching a debugger ends the stall")

        assertNull(recovery.breadcrumb, "a debugger-held stall must not be blamed on app code")
        assertTrue(recovery.clearScope, "the written context must still be cleared")
    }

    @Test
    fun topAppFramesAreCountedAcrossSamplesAndRankedSkippingFrameworkFrames() {
        val policy = stalledPolicy()
        repeat(3) { policy.recordSample(stackAt(sqlite, fooBar)) }
        repeat(2) { policy.recordSample(stackAt(bazQux)) }
        policy.recordSample(stackAt(frame("com.nuvio.app.ui.One", "off", "One.kt", 1)))
        policy.recordSample(stackAt(frame("com.nuvio.app.ui.Two", "off", "Two.kt", 2)))

        @Suppress("UNCHECKED_CAST")
        val top = policy.summary()["top_app_frames"] as List<String>

        assertEquals(3, top.size, "three hottest app frames, most frequent first, framework frames skipped")
        assertEquals("com.nuvio.app.ui.Foo.bar(Foo.kt:12) x3/7", top[0], "hottest first with its count")
        assertEquals("com.nuvio.app.ui.Baz.qux(Baz.kt:40) x2/7", top[1], "second hottest")
    }

    @Test
    fun anObfuscatedStackFallsBackToTheFirstNonPlatformFrame() {
        val policy = stalledPolicy()
        policy.recordSample(stackAt(sqlite, frame("kotlinx.coroutines.BuildersKt", "runBlocking", "Builders.kt", 1), frame("a.b.c", "d", "SourceFile", 77)))

        @Suppress("UNCHECKED_CAST")
        val top = policy.summary()["top_app_frames"] as List<String>

        assertEquals(listOf("a.b.c.d(SourceFile:77) x1/1"), top, "R8 renames packages so the first non-platform frame stands in")
    }

    @Test
    fun theHotStackIsTheMostFrequentStackTruncatedTo25Frames() {
        val policy = stalledPolicy()
        val deep = (1..40).map { frame("com.nuvio.app.deep.D$it", "f", "D.kt", it) }.toTypedArray()
        policy.recordSample(stackAt(bazQux))
        repeat(2) { policy.recordSample(deep) }

        val summary = policy.summary()
        @Suppress("UNCHECKED_CAST")
        val hot = summary["hot_stack"] as List<String>

        assertEquals(25, hot.size, "the hot stack is capped")
        assertEquals("com.nuvio.app.deep.D1.f(D.kt:1)", hot[0], "the hot stack is the most frequent one, top frame first")
        assertEquals(2, summary["hot_stack_samples"], "how many samples matched the hot stack")
    }

    @Test
    fun samplesStayBoundedByDecimationAndKeepTheirSpread() {
        val policy = MainThreadStallPolicy()
        var sampled = 0
        for (tick in 2..200) {
            val action = policy.onTick(nowMs = tick * 500L, pendingSinceMs = 0L, lastAckMs = 0L, debuggerAttached = false)
            if (action.sample) {
                sampled++
                policy.recordSample(stackAt(fooBar))
            }
        }

        val kept = policy.summary()["samples"] as Int
        assertTrue(kept <= 40, "never more than 40 samples are kept (kept $kept)")
        assertTrue(sampled < 199, "decimation thins the sampling rate on a long stall (sampled $sampled of 199 ticks)")
        assertTrue(kept >= 20, "a long stall still keeps a useful spread (kept $kept)")
    }

    @Test
    fun theSummaryCarriesOnlyDurationsCountsAndFrameNames() {
        val policy = stalledPolicy(now = 1_750L)
        policy.recordSample(stackAt(fooBar))

        val summary = policy.summary()

        assertEquals(
            setOf("blocked_ms", "samples", "top_app_frames", "hot_stack", "hot_stack_samples"),
            summary.keys,
            "no thread names, messages, URLs or user data may ride along",
        )
        assertEquals(1_750L, summary["blocked_ms"], "blocked time is measured from the posted ack")
    }

    @Test
    fun framesFormatAsClassMethodFileLine() {
        assertEquals("com.nuvio.app.ui.Foo.bar(Foo.kt:12)", MainThreadStallPolicy.formatFrame(fooBar), "a plain frame")
        assertEquals(
            "android.database.sqlite.SQLiteConnection.nativeExecute(Native Method)",
            MainThreadStallPolicy.formatFrame(sqlite),
            "a native frame",
        )
        assertEquals(
            "a.b.c(Unknown Source)",
            MainThreadStallPolicy.formatFrame(frame("a.b", "c", null, -1)),
            "a frame with no file",
        )
    }
}
