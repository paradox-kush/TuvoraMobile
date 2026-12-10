package com.nuvio.app.core.memory

import com.nuvio.app.core.contracts.MemoryTier

import kotlin.time.TimeSource
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * App-wide memory state: the base [MemoryTier] (set once by the platform probe at startup),
 * the transient pressure escalation over it, and the [BudgetRegistry] every in-memory cache
 * registers with.
 *
 * Public because the iOS host feeds pressure in from Swift (DispatchSource.memoryPressure in
 * iOSApp.swift — os_proc_available_memory is not reachable from Kotlin/Native without a
 * cinterop, verified against the 2.3.0 platform klibs). Android: TRIM_MEMORY_UI_HIDDEN/BACKGROUND
 * call [trimCaches] from NuvioApplication; foreground pressure comes in through [onTrimLevel]
 * (RUNNING_* trims, delivered below API 34 only) and [onSystemMemory] (the 30 s MemoryInfo sample
 * in AppExitReporter, pressure on API 34+), decided and debounced by [MemoryPressureSignalPolicy].
 * Desktop has no pressure source worth trusting (named gap — nothing is faked there).
 */
object AppMemory {

    internal val registry = BudgetRegistry()

    private val lock = SynchronizedObject()
    private val origin = TimeSource.Monotonic.markNow()
    private var base = MemoryTier.HIGH
    private var governor = MemoryPressureGovernor(base)
    private val pressureDebouncer = MemoryPressureSignalPolicy.Debouncer()

    private fun nowMs(): Long = origin.elapsedNow().inWholeMilliseconds

    /** Called once by the platform probe at startup; replaces the governor's base. */
    internal fun setBaseTier(tier: MemoryTier) = synchronized(lock) {
        if (tier != base) {
            base = tier
            governor = MemoryPressureGovernor(tier)
        }
    }

    /** The probe's resting tier — sizes fixed-at-creation budgets (image caches, buffers). */
    internal fun baseTier(): MemoryTier = synchronized(lock) { base }

    /**
     * The tier consumers should size NEW work by right now: base, dropped one level while
     * a pressure escalation holds (anti-flap semantics pinned in MemoryTierPolicyTest).
     */
    internal fun effectiveTier(): MemoryTier = synchronized(lock) { governor.effectiveTier(nowMs()) }

    /**
     * A platform pressure signal (iOS: DispatchSource warning/critical). Trims every
     * registered cache immediately — truth is on disk, so trimming on the FIRST sample is
     * safe — while the effective tier only escalates on the governor's 2+-consecutive rule.
     */
    fun onPressure() {
        synchronized(lock) { governor.onPressure(nowMs()) }
        registry.trimAll()
    }

    /** The platform's all-clear (iOS: DispatchSource normal). Never relaxes the hold early. */
    fun onRelax() = synchronized(lock) { governor.onRelax(nowMs()) }

    /** Android: an Application.onTrimMemory level; only RUNNING_* below API 34 count as pressure. */
    internal fun onTrimLevel(level: Int, apiLevel: Int) =
        deliver(MemoryPressureSignalPolicy.fromTrimLevel(level, apiLevel))

    /** Android: one ActivityManager.MemoryInfo sample from the 30 s diagnostics sampler. */
    internal fun onSystemMemory(sample: MemoryPressureSignalPolicy.SystemMemory, apiLevel: Int) =
        deliver(MemoryPressureSignalPolicy.fromSystemMemory(sample, apiLevel))

    private fun deliver(signal: MemoryPressureSignalPolicy.Signal) {
        val admitted = synchronized(lock) { pressureDebouncer.admit(signal, nowMs()) }
        when (admitted) {
            MemoryPressureSignalPolicy.Signal.PRESSURE -> onPressure()
            MemoryPressureSignalPolicy.Signal.RELAX -> onRelax()
            MemoryPressureSignalPolicy.Signal.NONE -> Unit
        }
    }

    /** Drops every registered cache (Android UI_HIDDEN/BACKGROUND trim; iOS pressure). */
    internal fun trimCaches() = registry.trimAll()
}
