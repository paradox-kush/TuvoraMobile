package com.nuvio.app.core.network

import kotlinx.coroutines.CompletionHandlerException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@OptIn(InternalCoroutinesApi::class)
class SafeCallCancelTest {
    private val inline = Executor { it.run() }

    @Test
    fun `a raw throwing handler escapes cancel as CompletionHandlerException (the B319 shape)`(): Unit = runBlocking {
        val job = launch(start = CoroutineStart.UNDISPATCHED) { delay(60_000) }
        job.invokeOnCompletion(onCancelling = true, invokeImmediately = true) { c ->
            if (c != null) throw IllegalStateException("socket close on main")
        }
        assertFailsWith<CompletionHandlerException> { job.cancel() }
        job.join()
    }

    @Test
    fun `a handler routed through SafeCallCancel never throws from cancel`(): Unit = runBlocking {
        val errors = mutableListOf<Throwable>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) { delay(60_000) }
        job.invokeOnCompletion(onCancelling = true, invokeImmediately = true) { c ->
            if (c != null) SafeCallCancel.offThread(inline, { errors += it }) { throw IllegalStateException("boom") }
        }
        job.cancel()
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(1, errors.size, "the failure is reported, not thrown")
    }

    @Test
    fun `a refusing executor falls back without throwing`() {
        val errors = mutableListOf<Throwable>()
        SafeCallCancel.offThread(Executor { throw RejectedExecutionException() }, { errors += it }) { throw IllegalStateException("x") }
        assertEquals(1, errors.size)
    }

    @Test
    fun `the action runs off the calling thread`() {
        val latch = java.util.concurrent.CountDownLatch(1)
        var ranOn: Thread? = null
        SafeCallCancel.offThread { ranOn = Thread.currentThread(); latch.countDown() }
        assertTrue(latch.await(2, java.util.concurrent.TimeUnit.SECONDS))
        assertTrue(ranOn !== Thread.currentThread())
    }
}
