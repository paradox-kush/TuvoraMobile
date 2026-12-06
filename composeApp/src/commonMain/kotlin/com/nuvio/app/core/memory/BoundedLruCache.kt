package com.nuvio.app.core.memory

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * Thread-safe LRU bounded by total WEIGHT (not entry count), so one policy serves "N items"
 * (weight 1 each) and "N channels across account lineups" (weight = list size). Pure: no I/O,
 * so eviction is unit-tested on both runners.
 *
 * Recency is insertion order of a plain [LinkedHashMap] (a read removes and re-inserts the key),
 * not the JVM-only access-order constructor, and eviction never holds an entry across a mutation
 * (Kotlin/Native invalidates map entries). The most recently written entry is never evicted by its
 * own insert, even when it alone exceeds [maxWeight]: a single oversized lineup must still be usable
 * by the call that just loaded it; it is simply the first to go when anything else arrives.
 */
internal class BoundedLruCache<K : Any, V : Any>(
    private val maxWeight: Int,
    private val weigher: (V) -> Int = { 1 },
) {
    private val lock = SynchronizedObject()
    private val map = LinkedHashMap<K, V>()
    private var weight = 0

    operator fun get(key: K): V? = synchronized(lock) {
        val value = map.remove(key) ?: return@synchronized null
        map[key] = value
        value
    }

    fun containsKey(key: K): Boolean = synchronized(lock) { map.containsKey(key) }

    fun put(key: K, value: V) = synchronized(lock) {
        map.remove(key)?.let { weight -= weigher(it) }
        map[key] = value
        weight += weigher(value)
        while (weight > maxWeight && map.size > 1) {
            val eldestKey = map.keys.first()
            val evicted = map.remove(eldestKey) ?: break
            weight -= weigher(evicted)
        }
    }

    operator fun set(key: K, value: V) = put(key, value)

    fun remove(key: K): V? = synchronized(lock) { map.remove(key)?.also { weight -= weigher(it) } }

    fun removeWhere(predicate: (K) -> Boolean) = synchronized(lock) {
        val doomed = map.keys.filter(predicate)
        for (k in doomed) map.remove(k)?.let { weight -= weigher(it) }
    }

    fun clear() = synchronized(lock) { map.clear(); weight = 0 }

    val size: Int get() = synchronized(lock) { map.size }
    val totalWeight: Int get() = synchronized(lock) { weight }
}
