package com.nuvio.app.core.telemetry

import com.nuvio.app.core.telemetry.internal.SdkStartupLane
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * TUVORA-ANDROID-TV-1V (the TV report; the phone ran the same code): `PostHogAndroid.setup` + `PostHog.register` +
 * `optIn`/`optOut` in Application.onCreate did the SDK's SharedPreferences and file work on Main (posthog-android
 * 3.63.0 does it on the calling thread; `register` waits in `SharedPreferences.edit()` for the file to load). The
 * start-up SDK work must run on the lane, never on the caller, and what is queued behind it must run after it.
 *
 * Red on the old shape: setup ran inline on the caller.
 */
class SdkStartupLaneTest {

    @Test
    fun `setup never runs on the calling thread`() {
        val lane = SdkStartupLane.newThread()
        val caller = Thread.currentThread()
        val ranOn = Collections.synchronizedList(mutableListOf<Thread>())

        lane.begin { ranOn += Thread.currentThread() }
        runBlocking { withTimeout(5_000) { lane.awaitSetUp() } }

        assertEquals(1, ranOn.size, "setup ran once")
        assertTrue(ranOn.none { it === caller }, "setup must not run on the caller (Main)")
    }

    @Test
    fun `steps queued after begin run after setup in order`() {
        val lane = SdkStartupLane.newThread()
        val calls = Collections.synchronizedList(mutableListOf<String>())
        val done = CountDownLatch(1)

        lane.begin { calls += "setup"; calls += "register_super_properties" }
        lane.submit { calls += "opt_in" }
        lane.submit { calls += "report_pending_exits"; done.countDown() }

        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("setup", "register_super_properties", "opt_in", "report_pending_exits"), calls.toList())
    }

    @Test
    fun `awaitSetUp returns even when setup throws or is skipped`() {
        val failing = SdkStartupLane.newThread()
        failing.begin { error("setup failed") }
        runBlocking { withTimeout(5_000) { failing.awaitSetUp() } }

        val skipped = SdkStartupLane.newThread()
        skipped.skip()
        runBlocking { withTimeout(5_000) { skipped.awaitSetUp() } }
    }

    @Test
    fun `a failing step does not stop the lane`() {
        val lane = SdkStartupLane.newThread()
        val done = CountDownLatch(1)

        lane.submit { error("boom") }
        lane.submit { done.countDown() }

        assertTrue(done.await(5, TimeUnit.SECONDS), "later steps still run")
    }
}
