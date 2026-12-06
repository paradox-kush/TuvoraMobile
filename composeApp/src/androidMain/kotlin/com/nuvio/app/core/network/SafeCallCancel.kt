package com.nuvio.app.core.network

import okhttp3.Call
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * B319: `Call.cancel()` from a coroutine cancellation handler.
 *
 * `invokeOnCompletion(onCancelling = true)` / `invokeOnCancellation` handlers run SYNCHRONOUSLY on the thread
 * that cancels the job, and one that throws is rethrown as `CompletionHandlerException` out of that
 * `cancel()` (TV: the Live guide died on main right after `iptv_load/timeout`, because `Call.cancel()` closed
 * a TLS socket on the main thread). Handlers must be fast and non-throwing, so the socket close is moved to a
 * daemon executor and nothing it throws can escape.
 */
object SafeCallCancel {
    private val closer: Executor by lazy {
        Executors.newCachedThreadPool { r -> Thread(r, "call-cancel").apply { isDaemon = true } }
    }

    fun cancel(call: Call) = offThread { call.cancel() }

    /** Runs [action] on [executor], swallowing anything it (or a refusing executor) throws into [onError]. */
    fun offThread(executor: Executor = closer, onError: (Throwable) -> Unit = {}, action: () -> Unit) {
        try {
            executor.execute { try { action() } catch (t: Throwable) { runCatching { onError(t) } } }
        } catch (t: Throwable) {
            try { action() } catch (t2: Throwable) { runCatching { onError(t2) } }
        }
    }
}
