package com.nuvio.app.core.memory

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BoundedLruCacheTest {

    @Test
    fun `filling past the cap evicts the oldest`() {
        val cache = BoundedLruCache<String, Int>(maxWeight = 3)
        listOf("a", "b", "c", "d").forEach { cache.put(it, 1) }
        assertNull(cache["a"], "oldest entry must be evicted")
        assertEquals(3, cache.size, "size stays at the cap")
        assertEquals(1, cache["d"], "newest survives")
    }

    @Test
    fun `reading an entry protects it from eviction`() {
        val cache = BoundedLruCache<String, Int>(maxWeight = 2)
        cache.put("a", 1); cache.put("b", 1)
        cache["a"]
        cache.put("c", 1)
        assertEquals(1, cache["a"], "recently read a survives")
        assertNull(cache["b"], "untouched b is the eldest")
    }

    @Test
    fun `a second account's lineup does not keep the first forever`() {
        val cache = BoundedLruCache<String, List<Int>>(maxWeight = 100) { it.size }
        cache.put("acc1", List(80) { it })
        cache.put("acc2", List(80) { it })
        assertNull(cache["acc1"], "acc1 pushed out by acc2")
        assertEquals(80, cache["acc2"]?.size)
        assertEquals(80, cache.totalWeight, "weight tracks channels held")
    }

    @Test
    fun `a single oversized entry still survives its own insert`() {
        val cache = BoundedLruCache<String, List<Int>>(maxWeight = 10) { it.size }
        cache.put("big", List(50) { it })
        assertEquals(50, cache["big"]?.size, "the lineup just loaded must be usable")
        cache.put("small", List(2) { it })
        assertNull(cache["big"], "oversized entry goes first once anything else arrives")
        assertEquals(2, cache["small"]?.size)
    }

    @Test
    fun `replacing a key does not double count weight`() {
        val cache = BoundedLruCache<String, List<Int>>(maxWeight = 100) { it.size }
        cache.put("a", List(60) { it })
        cache.put("a", List(70) { it })
        assertEquals(70, cache.totalWeight)
        assertEquals(1, cache.size)
    }

    @Test
    fun `removeWhere and clear release weight`() {
        val cache = BoundedLruCache<String, Int>(maxWeight = 10)
        cache.put("x|1", 1); cache.put("x|2", 1); cache.put("y|1", 1)
        cache.removeWhere { it.startsWith("x|") }
        assertEquals(1, cache.size)
        assertEquals(1, cache.totalWeight)
        cache.clear()
        assertTrue(cache.size == 0 && cache.totalWeight == 0, "trim empties the cache")
    }
}
