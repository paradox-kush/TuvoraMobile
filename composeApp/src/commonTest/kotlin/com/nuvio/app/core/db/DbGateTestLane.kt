package com.nuvio.app.core.db

import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlin.coroutines.CoroutineContext

/**
 * A serial dispatcher that can say "the calling thread is inside one of MY tasks right now". Tests use one lane as
 * the stand-in for the main thread and another as the gate's lane, so "this ran off the caller" is observable on
 * both JVM and Kotlin/Native without any java.* or platform thread API.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DbGateTestLane : CoroutineDispatcher() {
    private val view = Dispatchers.Default.limitedParallelism(1)
    private val inside = atomic(false)

    /** True only on the thread currently running a task of this lane. */
    val isRunningHere: Boolean get() = inside.value

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        view.dispatch(context, Runnable {
            inside.value = true
            try {
                block.run()
            } finally {
                inside.value = false
            }
        })
    }
}
