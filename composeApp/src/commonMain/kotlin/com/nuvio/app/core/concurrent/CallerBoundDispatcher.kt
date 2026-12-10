package com.nuvio.app.core.concurrent

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Delay
import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/**
 * Work that is deliberately NOT the caller's child (it may outlive a deadline the caller enforces) is started on
 * the caller's context minus its Job — which KEEPS the caller's dispatcher. On Apple platforms the caller is often
 * a Swift `await` through SKIE, whose dispatcher lives exactly as long as that one call: once the call returns,
 * SKIE stops it, and any later dispatch onto it is a `fatalError` ("Cannot dispatch blocks after the dispatcher
 * is stopped"). Detached work that finished after the caller had given up (a blocking connect that ignored
 * cancellation) did exactly that, crashing Apple TV (lab C4, 2026-12-07).
 *
 * Only a CALL-SCOPED caller dispatcher ([isCallScoped]: SKIE's, or one marked [CallScopedDispatcher]) is wrapped.
 * The wrapper runs the work on it while the caller is still waiting — same thread semantics as a direct call —
 * and, from [release] on (the caller is leaving), on [fallback] instead. The switch is atomic with respect to
 * dispatch: nothing reaches the caller's dispatcher once [release] has returned. Every other caller (Main,
 * Default, a test scheduler) keeps its dispatcher for the whole detached work, as before: late work still lands
 * where the caller expects it, and virtual time still drives it in tests.
 */
open class CallerBoundDispatcher internal constructor(
    private val caller: CoroutineDispatcher,
    private val fallback: CoroutineDispatcher,
) : CoroutineDispatcher() {
    private val lock = SynchronizedObject()
    private var released = false

    /** The caller is leaving: every later dispatch goes to the fallback. Idempotent. */
    fun release() = synchronized(lock) { released = true }

    override fun isDispatchNeeded(context: CoroutineContext): Boolean =
        synchronized(lock) { released || caller.isDispatchNeeded(context) }

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        val target = synchronized(lock) {
            // Dispatched under the lock so release() cannot slip between the check and the hand-off.
            if (!released) {
                caller.dispatch(context, block)
                return
            }
            fallback
        }
        target.dispatch(context, block)
    }

    /** Keeps the caller's timer when the caller has one. */
    @OptIn(InternalCoroutinesApi::class)
    private class WithDelay(
        caller: CoroutineDispatcher,
        fallback: CoroutineDispatcher,
        private val delay: Delay,
    ) : CallerBoundDispatcher(caller, fallback), Delay {
        override fun scheduleResumeAfterDelay(timeMillis: Long, continuation: CancellableContinuation<Unit>) =
            delay.scheduleResumeAfterDelay(timeMillis, continuation)

        override fun invokeOnTimeout(timeMillis: Long, block: Runnable, context: CoroutineContext): DisposableHandle =
            delay.invokeOnTimeout(timeMillis, block, context)
    }

    companion object {
        /**
         * The dispatcher for work detached from the current caller, or null when the caller's dispatcher outlives
         * the call (keep using it, as before).
         */
        suspend fun forCurrentCaller(fallback: CoroutineDispatcher = Dispatchers.Default): CallerBoundDispatcher? {
            val caller = coroutineContext[ContinuationInterceptor] as? CoroutineDispatcher ?: return null
            return if (isCallScoped(caller)) of(caller, fallback) else null
        }

        /** SKIE's per-call dispatcher (any `co.touchlab.skie.*` dispatcher), or one marked [CallScopedDispatcher]. */
        fun isCallScoped(dispatcher: CoroutineDispatcher): Boolean =
            dispatcher is CallScopedDispatcher ||
                dispatcher::class.qualifiedName?.startsWith("co.touchlab.skie.") == true

        @OptIn(InternalCoroutinesApi::class)
        internal fun of(caller: CoroutineDispatcher, fallback: CoroutineDispatcher): CallerBoundDispatcher =
            if (caller is Delay) WithDelay(caller, fallback, caller) else CallerBoundDispatcher(caller, fallback)
    }
}

/** Marks a dispatcher that lives only as long as one call, like SKIE's per-`await` dispatcher. */
interface CallScopedDispatcher

/**
 * Context for detached work: no Job of the caller's. With a [CallerBoundDispatcher] (call-scoped caller) the work
 * never outlives the caller on its dispatcher; without one the caller's own dispatcher is kept.
 */
suspend fun detachedFromCaller(dispatcher: CallerBoundDispatcher?): CoroutineContext {
    val base = coroutineContext.minusKey(Job)
    return if (dispatcher == null) base else base.minusKey(ContinuationInterceptor) + dispatcher
}
