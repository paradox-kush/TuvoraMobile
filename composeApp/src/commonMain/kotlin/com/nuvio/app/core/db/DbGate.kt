package com.nuvio.app.core.db

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.IO
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.TimeSource

/**
 * Where a slow database operation is reported. A PORT: the store code never names telemetry; the
 * composition root ([com.nuvio.app.registerLogicFeatureContributions]) registers one that emits `db_slow_op`.
 * Carries a store NAME, a duration and a flag only: no SQL, no ids, no hosts.
 */
fun interface DbSlowOpSink {
    fun onSlowOp(store: String, durationMs: Long, callerOnMain: Boolean)
}

/** Process-wide holder for the [DbSlowOpSink] (unregistered, e.g. in a test: slow ops are dropped). */
object DbSlowOpAccess {
    private var sink: DbSlowOpSink? = null
    fun register(sink: DbSlowOpSink) { this.sink = sink }
    internal fun current(): DbSlowOpSink? = sink
    internal fun resetForTest() { sink = null }
}

/**
 * Serialises ONE SQLite connection AND keeps its SQL off the caller's thread.
 *
 * The stores used to guard their lazily opened connection with a bare `Mutex`: waiting suspended, but once
 * the lock was held the SQL (the lazy open, schema migrations with DROP TABLE, big write transactions) ran on
 * whatever thread called, very often Main. iOS kills the app when Main is blocked for seconds (0x8badf00d).
 *
 * Rules this class enforces by construction:
 *  - the hop to [dispatcher] comes FIRST and the mutex second, so the mutex is never held across a dispatch hop
 *    and a queued caller never parks the DB thread while the holder needs that thread;
 *  - [block] is NOT suspend: nothing may suspend inside a transaction (do suspend work outside the lock);
 *  - the dispatcher is `Dispatchers.IO.limitedParallelism(1)` per store, so a store's work is serial on its own
 *    lane and two stores never queue behind each other.
 *
 * A call that is already cancelled does not run (withContext refuses to start): a write that must run on a
 * cancel path is wrapped in `withContext(NonCancellable)` by its caller.
 *
 * [name] is the store label in `db_slow_op` (a fixed identifier, never user data).
 */
internal class DbGate internal constructor(
    private val name: String,
    dispatcher: CoroutineDispatcher,
    private val slowThresholdMs: Long,
    private val clockMs: () -> Long,
    private val callerOnMain: () -> Boolean,
    private val sink: () -> DbSlowOpSink?,
) {
    constructor(name: String) : this(
        name = name,
        dispatcher = defaultDispatcher(),
        slowThresholdMs = SLOW_OP_THRESHOLD_MS,
        clockMs = { monotonicMs() },
        callerOnMain = { isMainThread() },
        sink = { DbSlowOpAccess.current() },
    )

    /** Test seam: where blocks run. Production never changes it. */
    internal var dispatcher: CoroutineDispatcher = dispatcher

    private val mutex = Mutex()
    private var lastReportedAtMs: Long = NEVER

    suspend fun <T> withLock(block: () -> T): T {
        // Captured BEFORE the hop: it is the caller's thread we are labelling.
        // A probe that cannot answer (a host unit test with no Looper) just means "not Main"; it never fails the query.
        val fromMain = runCatching { callerOnMain() }.getOrDefault(false)
        return withContext(dispatcher) {
            mutex.withLock {
                val start = clockMs()
                try {
                    block()
                } finally {
                    reportIfSlow(start, fromMain)
                }
            }
        }
    }

    // Runs under the mutex, so lastReportedAtMs needs no further guard.
    private fun reportIfSlow(start: Long, fromMain: Boolean) {
        val now = clockMs()
        val took = now - start
        if (took <= slowThresholdMs) return
        // At most one report per store per window: a stuck disk must not turn into an event storm.
        if (lastReportedAtMs != NEVER && now - lastReportedAtMs < REPORT_WINDOW_MS) return
        lastReportedAtMs = now
        runCatching { sink()?.onSlowOp(name, took, fromMain) }
    }

    internal companion object {
        const val SLOW_OP_THRESHOLD_MS = 1_000L
        const val REPORT_WINDOW_MS = 60_000L
        private const val NEVER = Long.MIN_VALUE

        @OptIn(ExperimentalCoroutinesApi::class)
        fun defaultDispatcher(): CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)

        private val origin = TimeSource.Monotonic.markNow()
        fun monotonicMs(): Long = origin.elapsedNow().inWholeMilliseconds
    }
}
