package com.nuvio.app.features.iptv.content

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.nuvio.app.core.db.DbOpenRecoveryAccess
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/**
 * TUVORA-DESKTOP-4 (Desktop 1.23.1, fatal): `disk I/O error` (1546, SQLITE_IOERR_TRUNCATE) at `PRAGMA user_version`
 * inside the content store's first open escaped `ingestMeta` and crashed the app. The store is a rebuildable cache,
 * so the open now resets the file, or runs the session in memory; only our own SQL being wrong still throws.
 * Before the fix the first two tests fail: `ingestMeta` throws the driver's error.
 */
class IptvContentDbOpenRecoveryTest {

    /** What androidx.sqlite's bundled driver throws: "Error code: N, message: text". */
    private class DriverFailure(message: String) : RuntimeException(message)

    /** A connection whose every statement fails the way the Sentry event did (`prepare` → `step` on the file). */
    private class BrokenConnection(private val failure: String) : SQLiteConnection {
        var closed = false
        override fun prepare(sql: String): SQLiteStatement = throw DriverFailure(failure)
        override fun close() { closed = true }
    }

    private val reports = mutableListOf<Triple<String, String, Int>>()
    private var deletes = 0

    @BeforeTest
    fun setUp() = runBlocking {
        IptvContentDb.closeForTests()
        reports.clear()
        deletes = 0
        DbOpenRecoveryAccess.register { store, outcome, code -> reports += Triple(store, outcome, code) }
        IptvContentDbDriver.deleteForTests = { deletes++ }
        IptvContentDbDriver.openInMemoryForTests = { BundledSQLiteDriver().open(":memory:") }
    }

    @AfterTest
    fun tearDown() = runBlocking {
        IptvContentDb.closeForTests()
        IptvContentDbDriver.openForTests = null
        IptvContentDbDriver.deleteForTests = null
        IptvContentDbDriver.openInMemoryForTests = null
        DbOpenRecoveryAccess.resetForTest()
    }

    private suspend fun ingestOneChannel(pid: String) {
        IptvContentDb.beginIngest(pid)
        IptvContentDb.insertChunk(
            pid,
            listOf(IptvStreamRow(sid = 1, name = "Ch 1", logo = null, tvgId = null, categoryId = "news", url = "http://h/1.ts", ext = null)),
            emptyList(), emptyList(), emptyList(),
            listOf(Triple("live", "news", "News")),
        )
        IptvContentDb.finishIngest(pid, 1, 0, 0)
    }

    @Test
    fun `a disk I-O error on first open resets the file and the store works`() = runBlocking<Unit> {
        val broken = BrokenConnection("Error code: 1546, message: disk I/O error")
        var opens = 0
        IptvContentDbDriver.openForTests = { if (opens++ == 0) broken else BundledSQLiteDriver().open(":memory:") }

        assertNull(IptvContentDb.ingestMeta("p1"), "a reset cache reads as never ingested (so the catalog re-ingests)")
        assertEquals(1, deletes, "the damaged file was deleted once")
        assertEquals(true, broken.closed, "the broken connection was closed before the delete")
        assertEquals(listOf(Triple("iptv_content", "reset_ok", 1546)), reports, "one closed-vocabulary report")

        ingestOneChannel("p1")
        assertNotNull(IptvContentDb.ingestMeta("p1"), "the fresh file takes the re-ingest")
    }

    @Test
    fun `a file that stays broken runs the session in memory`() = runBlocking<Unit> {
        IptvContentDbDriver.openForTests = { BrokenConnection("Error code: 1546, message: disk I/O error") }

        assertNull(IptvContentDb.ingestMeta("p1"), "no crash: an empty in-memory cache")
        assertEquals(1, deletes, "one reset only")
        assertEquals(listOf(Triple("iptv_content", "memory_fallback", 1546)), reports, "reported as the memory fallback")

        ingestOneChannel("p1")
        assertNotNull(IptvContentDb.ingestMeta("p1"), "the session still ingests and browses")
    }

    @Test
    fun `our own broken SQL still throws and deletes nothing`() {
        IptvContentDbDriver.openForTests = { BrokenConnection("Error code: 1, message: near \"CREAT\": syntax error") }

        assertFailsWith<DriverFailure> { runBlocking { IptvContentDb.ingestMeta("p1") } }
        assertEquals(0, deletes, "a programmer error is not a damaged file")
        assertTrue(reports.isEmpty(), "and is not reported as a recovery")
    }
}
