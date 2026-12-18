package com.nuvio.app.features.trakt

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MigratingStringFileStoreTest {
    private class Files(var failWrites: Boolean = false) : StringFileBackend {
        val map = mutableMapOf<String, String>()
        var writes = 0
        override fun read(name: String) = map[name]
        override fun write(name: String, value: String): Boolean {
            writes++
            if (failWrites) return false
            map[name] = value
            return true
        }
        override fun delete(name: String) { map.remove(name) }
    }

    private class Legacy(vararg entries: Pair<String, String>) : LegacyStringBackend {
        val map = mutableMapOf(*entries)
        override fun read(key: String) = map[key]
        override fun remove(key: String) { map.remove(key) }
    }

    @Test
    fun `a value still in user defaults moves to a file once`() {
        val files = Files()
        val legacy = Legacy("trakt_sync_snapshot_1" to "{big}")
        val store = MigratingStringFileStore(files, legacy)

        assertEquals("{big}", store.load("trakt_sync_snapshot_1"))
        assertEquals("{big}", files.map["trakt_sync_snapshot_1"])
        assertNull(legacy.map["trakt_sync_snapshot_1"], "removed from defaults after the file landed")

        assertEquals("{big}", store.load("trakt_sync_snapshot_1"))
        assertEquals(1, files.writes, "migrated once, then read from the file")
    }

    @Test
    fun `a failed file write keeps the only copy in defaults`() {
        val legacy = Legacy("k" to "v")
        val store = MigratingStringFileStore(Files(failWrites = true), legacy)

        assertEquals("v", store.load("k"))
        assertEquals("v", legacy.map["k"])
    }

    @Test
    fun `saves go to the file and clear any legacy copy`() {
        val files = Files()
        val legacy = Legacy("k" to "old")
        val store = MigratingStringFileStore(files, legacy)

        store.save("k", "new")

        assertEquals("new", files.map["k"])
        assertNull(legacy.map["k"])
        assertEquals("new", store.load("k"))
    }

    @Test
    fun `remove clears both stores`() {
        val files = Files().apply { map["k"] = "v" }
        val legacy = Legacy("k" to "v")
        val store = MigratingStringFileStore(files, legacy)

        store.remove("k")

        assertNull(store.load("k"))
    }
}
