package com.nuvio.app.core.db

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import com.nuvio.app.core.db.CacheDbOpenRecoveryPolicy.Action
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * TUVORA-DESKTOP-4: a rebuildable cache database that will not open is reset, then moved to memory, and only a
 * programmer error still throws. Pure: the errors are built from the texts the SQLite drivers really produce.
 */
class CacheDbOpenRecoveryTest {

    /** What androidx.sqlite's bundled driver throws (its message format: "Error code: N, message: text"). */
    private class DriverFailure(message: String) : RuntimeException(message)

    private fun bundled(code: Int, text: String) = DriverFailure("Error code: $code, message: $text")

    // --- the policy -------------------------------------------------------------------------------

    @Test
    fun `the Sentry disk I-O error resets the file first`() {
        val error = bundled(1546, "disk I/O error")
        assertEquals(1546, CacheDbOpenRecoveryPolicy.resultCode(error), "the extended code is read from the message")
        assertEquals(Action.RESET_AND_RETRY, CacheDbOpenRecoveryPolicy.decide(error, resetAttempted = false), "first failure")
        assertEquals(Action.FALL_BACK_TO_MEMORY, CacheDbOpenRecoveryPolicy.decide(error, resetAttempted = true), "after the reset")
    }

    @Test
    fun `every file-level failure is reset then moved to memory`() {
        val fileFailures = listOf(
            bundled(11, "database disk image is malformed"),
            bundled(26, "file is not a database"),
            bundled(13, "database or disk is full"),
            bundled(14, "unable to open database file"),
            bundled(8, "attempt to write a readonly database"),
            bundled(3, "access permission denied"),
            bundled(266, "disk I/O error"), // SQLITE_IOERR_READ
        )
        for (error in fileFailures) {
            assertEquals(Action.RESET_AND_RETRY, CacheDbOpenRecoveryPolicy.decide(error, resetAttempted = false), error.message)
            assertEquals(Action.FALL_BACK_TO_MEMORY, CacheDbOpenRecoveryPolicy.decide(error, resetAttempted = true), error.message)
        }
    }

    @Test
    fun `the Android framework message and class shapes are read too`() {
        val framework = DriverFailure("disk I/O error (code 1546 SQLITE_IOERR_TRUNCATE)")
        assertEquals(1546, CacheDbOpenRecoveryPolicy.resultCode(framework), "framework '(code N' form")
        val noNumber = DriverFailure("database disk image is malformed")
        assertEquals(CacheDbOpenRecoveryPolicy.SQLITE_CORRUPT, CacheDbOpenRecoveryPolicy.resultCode(noNumber), "text only")
        val wrapped = IllegalStateException("store failed", bundled(1546, "disk I/O error"))
        assertEquals(Action.RESET_AND_RETRY, CacheDbOpenRecoveryPolicy.decide(wrapped, resetAttempted = false), "read from the cause")
    }

    @Test
    fun `a file another connection holds is never deleted`() {
        assertEquals(Action.FALL_BACK_TO_MEMORY, CacheDbOpenRecoveryPolicy.decide(bundled(5, "database is locked"), resetAttempted = false), "busy")
        assertEquals(Action.FALL_BACK_TO_MEMORY, CacheDbOpenRecoveryPolicy.decide(bundled(6, "database table is locked"), resetAttempted = false), "locked")
    }

    @Test
    fun `a programmer error still throws`() {
        val ownSql = listOf(
            bundled(1, "near \"CREAT\": syntax error"),
            bundled(1, "no such table: channelz"),
            bundled(21, "bad parameter or other API misuse"),
            bundled(19, "UNIQUE constraint failed"),
            IllegalStateException("IptvContentDbDriver.initialize(context) not called"),
            CancellationException("left"),
        )
        for (error in ownSql) {
            assertEquals(Action.RETHROW, CacheDbOpenRecoveryPolicy.decide(error, resetAttempted = false), error.message)
        }
        assertNull(CacheDbOpenRecoveryPolicy.resultCode(IllegalStateException("not SQLite")), "no code in a non-SQLite error")
    }

    // --- the opener -------------------------------------------------------------------------------

    private class FakeConnection(val name: String) : SQLiteConnection {
        var closed = false
        override fun prepare(sql: String): SQLiteStatement = error("not used")
        override fun close() { closed = true }
    }

    private class Recorder {
        val events = mutableListOf<String>()
        val reports = mutableListOf<Pair<CacheDbOpenOutcome, Int>>()
    }

    private fun open(
        recorder: Recorder,
        fileOpens: MutableList<() -> FakeConnection>,
        initialise: (SQLiteConnection) -> Unit,
    ): SQLiteConnection = openCacheDbRecovering(
        store = "test",
        openFile = { recorder.events += "open"; fileOpens.removeAt(0)() },
        deleteFiles = { recorder.events += "delete" },
        openInMemory = { recorder.events += "memory"; FakeConnection("memory") },
        initialise = initialise,
        report = { outcome, code -> recorder.reports += outcome to code },
    )

    @Test
    fun `a healthy file opens with no reset and no report`() {
        val recorder = Recorder()
        val file = FakeConnection("file")
        val c = open(recorder, mutableListOf({ file }), initialise = {})
        assertSame(file, c, "the file connection")
        assertEquals(listOf("open"), recorder.events, "one open")
        assertTrue(recorder.reports.isEmpty(), "nothing to report")
    }

    @Test
    fun `an initialise I-O error closes the broken connection then resets and reports reset_ok`() {
        val recorder = Recorder()
        val broken = FakeConnection("broken")
        val fresh = FakeConnection("fresh")
        val c = open(recorder, mutableListOf({ broken }, { fresh }), initialise = { conn ->
            if ((conn as FakeConnection).name == "broken") throw bundled(1546, "disk I/O error")
        })
        assertSame(fresh, c, "the fresh file")
        assertTrue(broken.closed, "closed before the delete (Windows will not delete an open file)")
        assertEquals(listOf("open", "delete", "open"), recorder.events, "open, reset, reopen")
        assertEquals(listOf(CacheDbOpenOutcome.RESET_OK to 1546), recorder.reports, "reported once with the code")
    }

    @Test
    fun `a file still broken after the reset falls back to memory`() {
        val recorder = Recorder()
        val c = open(recorder, mutableListOf({ FakeConnection("a") }, { FakeConnection("b") }), initialise = { conn ->
            if ((conn as FakeConnection).name != "memory") throw bundled(1546, "disk I/O error")
        })
        assertEquals("memory", (c as FakeConnection).name, "the in-memory connection")
        assertEquals(listOf("open", "delete", "open", "memory"), recorder.events, "one reset only")
        assertEquals(listOf(CacheDbOpenOutcome.MEMORY_FALLBACK to 1546), recorder.reports, "reported once")
    }

    @Test
    fun `a busy file goes to memory without deleting`() {
        val recorder = Recorder()
        val c = open(recorder, mutableListOf<() -> FakeConnection>({ throw bundled(5, "database is locked") }), initialise = {})
        assertEquals("memory", (c as FakeConnection).name, "the in-memory connection")
        assertEquals(listOf("open", "memory"), recorder.events, "no delete")
        assertEquals(listOf(CacheDbOpenOutcome.MEMORY_FALLBACK to 5), recorder.reports, "reported")
    }

    @Test
    fun `our own SQL error is rethrown with no reset`() {
        val recorder = Recorder()
        val syntax = bundled(1, "near \"CREAT\": syntax error")
        val thrown = assertFailsWith<DriverFailure> {
            open(recorder, mutableListOf({ FakeConnection("file") }), initialise = { throw syntax })
        }
        assertSame(syntax, thrown, "the original error")
        assertEquals(listOf("open"), recorder.events, "no delete and no memory fallback")
        assertTrue(recorder.reports.isEmpty(), "not reported as a recovery")
    }
}
