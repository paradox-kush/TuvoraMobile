package com.nuvio.app.core.concurrent

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CallerBoundDispatcherTest {
    private class Counting : CoroutineDispatcher() {
        var count = 0
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            count++
            block.run()
        }
    }

    @Test
    fun `work runs on the caller dispatcher while the caller waits`() {
        val caller = Counting()
        val fallback = Counting()
        val bound = CallerBoundDispatcher.of(caller, fallback)

        bound.dispatch(EmptyCoroutineContext, Runnable { })

        assertEquals(1, caller.count)
        assertEquals(0, fallback.count)
    }

    @Test
    fun `after release nothing reaches the caller dispatcher`() {
        val caller = Counting()
        val fallback = Counting()
        val bound = CallerBoundDispatcher.of(caller, fallback)

        bound.release()
        bound.dispatch(EmptyCoroutineContext, Runnable { })

        assertEquals(0, caller.count)
        assertEquals(1, fallback.count)
        assertTrue(bound.isDispatchNeeded(EmptyCoroutineContext), "a released dispatcher never runs work inline")
    }

    @Test
    fun `only a call-scoped caller dispatcher is rebound`() {
        assertFalse(CallerBoundDispatcher.isCallScoped(Dispatchers.Default))
        assertFalse(CallerBoundDispatcher.isCallScoped(Counting()))
        assertTrue(CallerBoundDispatcher.isCallScoped(StoppableDispatcher(Counting())))
    }
}
