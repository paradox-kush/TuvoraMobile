package com.nuvio.app.core.concurrent

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlin.coroutines.CoroutineContext

/**
 * Stands in for the dispatcher SKIE gives a Swift `await` of a Kotlin suspend call: it lives exactly as long as
 * that call, and SKIE `fatalError`s on any dispatch after it is stopped. Here a late dispatch is counted (and
 * still run, so the test can finish) instead of crashing.
 */
class StoppableDispatcher(private val delegate: CoroutineDispatcher) : CoroutineDispatcher(), CallScopedDispatcher {
    private val lock = SynchronizedObject()
    private var stopped = false
    private var late = 0

    fun stop() = synchronized(lock) { stopped = true }

    val lateDispatches: Int get() = synchronized(lock) { late }

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        synchronized(lock) { if (stopped) late++ }
        delegate.dispatch(context, block)
    }
}
