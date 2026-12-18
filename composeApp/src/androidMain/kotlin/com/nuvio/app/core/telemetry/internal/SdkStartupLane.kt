package com.nuvio.app.core.telemetry.internal

import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlinx.coroutines.CompletableDeferred

/**
 * The analytics SDK's start-up, off the calling (main) thread.
 *
 * TUVORA-ANDROID-TV-1V (Background ANR during a headless start; the phone ran the same code): verified against the
 * posthog-android 3.63.0 / posthog 6.35.0 sources, `PostHogAndroid.setup` does its file and SharedPreferences work
 * on the CALLING thread, `PostHog.register` -> `PostHogSharedPreferences.setValue` takes the store's lock and calls
 * `SharedPreferences.edit()` (which waits for the file to finish loading), and `optIn`/`optOut` write the same store.
 *
 * So setup, its super properties and every opt change run here, one thread, in submission order; work that needs a
 * set-up SDK (the exit report's thread, the crash send) is queued behind it or waits for [awaitSetUp]. The SDK sets
 * its `@Volatile enabled` flag after its config, so a capture from another thread sees a set-up SDK or a disabled
 * one, and it posts its lifecycle observer to Main itself when set up off Main.
 */
internal class SdkStartupLane(private val executor: Executor) {
    private val setUp = CompletableDeferred<Unit>()

    /** Runs [step] on the lane after everything queued before it; a failing step never stops the next. */
    fun submit(step: () -> Unit) = executor.execute { runCatching(step) }

    /** Queues the SDK setup; [awaitSetUp] returns once it ran, failed or not. */
    fun begin(setup: () -> Unit) = submit {
        try {
            setup()
        } finally {
            setUp.complete(Unit)
        }
    }

    /** No SDK this process (QA lab, host test): nothing to wait for. */
    fun skip() {
        setUp.complete(Unit)
    }

    suspend fun awaitSetUp() = setUp.await()

    companion object {
        const val THREAD_NAME = "startup-analytics"

        fun newThread(): SdkStartupLane = SdkStartupLane(
            Executors.newSingleThreadExecutor { r -> Thread(r, THREAD_NAME).apply { isDaemon = true } },
        )
    }
}
