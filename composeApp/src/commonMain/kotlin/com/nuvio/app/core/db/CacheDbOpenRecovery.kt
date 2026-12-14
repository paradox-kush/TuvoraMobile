package com.nuvio.app.core.db

import androidx.sqlite.SQLiteConnection
import kotlin.coroutines.cancellation.CancellationException

/**
 * Where a cache database that could not be opened, and was recovered, is reported. A PORT, like [DbSlowOpSink]:
 * the store code never names telemetry; the composition root registers one that sends `db_open_recovered`.
 * Carries a store NAME, a closed-vocabulary outcome and the SQLite result code only: no path, no message.
 */
fun interface DbOpenRecoverySink {
    fun onRecovered(store: String, outcome: String, sqliteCode: Int)
}

/** Process-wide holder for the [DbOpenRecoverySink] (unregistered, e.g. in a test: the report is dropped). */
object DbOpenRecoveryAccess {
    private var sink: DbOpenRecoverySink? = null
    fun register(sink: DbOpenRecoverySink) { this.sink = sink }
    internal fun current(): DbOpenRecoverySink? = sink
    internal fun resetForTest() { sink = null }
}

/**
 * TUVORA-DESKTOP-4: what to do when a REBUILDABLE CACHE database fails to open or initialise.
 *
 * Desktop 1.23.1 crashed the whole app, repeatedly, on `disk I/O error` (1546, SQLITE_IOERR_TRUNCATE) inside the
 * IPTV content store's first open: the exception escaped the store's lock into an uncaught coroutine. Every table
 * in such a store can be rebuilt (the catalog re-ingests, the guide re-fetches), so a damaged or unusable file must
 * cost a refresh, never the app. Pure: it reads only the error, so it is tested without SQLite or a disk.
 *
 *  - The FILE is the problem (I/O error, corrupt, not a database, full, cannot open, read-only, permission):
 *    [Action.RESET_AND_RETRY] once (delete the file and its siblings, open a fresh one); if that fails too,
 *    [Action.FALL_BACK_TO_MEMORY] (the session works; the cache is rebuilt on the next launch).
 *  - Another connection HOLDS the file (busy / locked): [Action.FALL_BACK_TO_MEMORY] straight away. Deleting a file
 *    someone else has open is never the fix.
 *  - Anything else, above all our own SQL being wrong (SQLITE_ERROR = a syntax error or a missing table, misuse,
 *    constraint, range) or a non-SQLite exception: [Action.RETHROW]. Hiding a programmer error behind an empty
 *    cache would turn a crash that gets fixed into a feature that silently never works.
 */
internal object CacheDbOpenRecoveryPolicy {

    enum class Action { RESET_AND_RETRY, FALL_BACK_TO_MEMORY, RETHROW }

    // SQLite primary result codes (https://www.sqlite.org/rescode.html). Extended codes carry the primary in the low byte.
    const val SQLITE_PERM = 3
    const val SQLITE_BUSY = 5
    const val SQLITE_LOCKED = 6
    const val SQLITE_READONLY = 8
    const val SQLITE_IOERR = 10
    const val SQLITE_CORRUPT = 11
    const val SQLITE_FULL = 13
    const val SQLITE_CANTOPEN = 14
    const val SQLITE_PROTOCOL = 15
    const val SQLITE_NOLFS = 22
    const val SQLITE_NOTADB = 26

    /** Reported when the code could not be read from the error (closed vocabulary: a number, never text). */
    const val UNKNOWN_CODE = -1

    private val FILE_FAILURES = setOf(
        SQLITE_PERM, SQLITE_READONLY, SQLITE_IOERR, SQLITE_CORRUPT, SQLITE_FULL, SQLITE_CANTOPEN,
        SQLITE_PROTOCOL, SQLITE_NOLFS, SQLITE_NOTADB,
    )
    private val CONTENTION = setOf(SQLITE_BUSY, SQLITE_LOCKED)

    /** `androidx.sqlite` bundled driver: "Error code: 1546, message: disk I/O error". */
    private val BUNDLED_CODE = Regex("""Error code:\s*(\d+)""")

    /** Android framework SQLite: "disk I/O error (code 1546 SQLITE_IOERR_TRUNCATE)". */
    private val FRAMEWORK_CODE = Regex("""\(code\s+(\d+)""")

    /** sqlite3_errstr() texts, for an error that carries no number. */
    private val MESSAGE_CODES = listOf(
        "disk i/o error" to SQLITE_IOERR,
        "database disk image is malformed" to SQLITE_CORRUPT,
        "file is not a database" to SQLITE_NOTADB,
        "database or disk is full" to SQLITE_FULL,
        "unable to open database file" to SQLITE_CANTOPEN,
        "attempt to write a readonly database" to SQLITE_READONLY,
        "access permission denied" to SQLITE_PERM,
        "database is locked" to SQLITE_BUSY,
        "database table is locked" to SQLITE_LOCKED,
    )

    /** Android framework exception classes (android.database.sqlite), matched by simple name to stay common code. */
    private val CLASS_CODES = mapOf(
        "SQLiteDiskIOException" to SQLITE_IOERR,
        "SQLiteDatabaseCorruptException" to SQLITE_CORRUPT,
        "SQLiteFullException" to SQLITE_FULL,
        "SQLiteCantOpenDatabaseException" to SQLITE_CANTOPEN,
        "SQLiteReadOnlyDatabaseException" to SQLITE_READONLY,
        "SQLiteAccessPermException" to SQLITE_PERM,
        "SQLiteDatabaseLockedException" to SQLITE_BUSY,
        "SQLiteTableLockedException" to SQLITE_LOCKED,
    )

    /**
     * The SQLite result code the error names (extended where the driver gives it, e.g. 1546), read from the error or
     * its causes; null when nothing in it is SQLite's.
     */
    fun resultCode(error: Throwable): Int? {
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < 4) {
            codeOf(current)?.let { return it }
            current = current.cause
            depth++
        }
        return null
    }

    private fun codeOf(error: Throwable): Int? {
        val message = error.message.orEmpty()
        (BUNDLED_CODE.find(message) ?: FRAMEWORK_CODE.find(message))?.groupValues?.get(1)?.toIntOrNull()?.let { return it }
        CLASS_CODES[error::class.simpleName]?.let { return it }
        val lower = message.lowercase()
        return MESSAGE_CODES.firstOrNull { (text, _) -> text in lower }?.second
    }

    /** [resetAttempted] = the file was already deleted and re-opened once in this open. */
    fun decide(error: Throwable, resetAttempted: Boolean): Action {
        if (error is CancellationException) return Action.RETHROW
        val primary = resultCode(error)?.and(0xFF) ?: return Action.RETHROW
        return when (primary) {
            in FILE_FAILURES -> if (resetAttempted) Action.FALL_BACK_TO_MEMORY else Action.RESET_AND_RETRY
            in CONTENTION -> Action.FALL_BACK_TO_MEMORY
            else -> Action.RETHROW
        }
    }
}

/** The closed vocabulary `db_open_recovered` reports. */
internal enum class CacheDbOpenOutcome(val wire: String) {
    /** The damaged file was deleted and a fresh one opened: the cache refills on its next refresh. */
    RESET_OK("reset_ok"),

    /** The file stays unusable: this session runs on an in-memory database; the next launch tries the file again. */
    MEMORY_FALLBACK("memory_fallback"),
}

/**
 * Opens a rebuildable-cache database and runs its schema [initialise], recovering per [CacheDbOpenRecoveryPolicy]
 * instead of throwing. A connection whose initialise failed is closed before anything is deleted (Windows refuses to
 * delete an open file). A programmer error, or an in-memory open that fails too, still throws: there is nothing
 * left to fall back to.
 *
 * Call inside the store's [DbGate] (it does blocking I/O and is not re-entrant).
 */
internal fun openCacheDbRecovering(
    store: String,
    openFile: () -> SQLiteConnection,
    deleteFiles: () -> Unit,
    openInMemory: () -> SQLiteConnection,
    initialise: (SQLiteConnection) -> Unit,
    report: (CacheDbOpenOutcome, Int) -> Unit = { outcome, code ->
        runCatching { DbOpenRecoveryAccess.current()?.onRecovered(store, outcome.wire, code) }
    },
): SQLiteConnection {
    val firstError = try {
        return openInitialised(openFile, initialise)
    } catch (t: Throwable) {
        t
    }
    val code = CacheDbOpenRecoveryPolicy.resultCode(firstError) ?: CacheDbOpenRecoveryPolicy.UNKNOWN_CODE
    var action = CacheDbOpenRecoveryPolicy.decide(firstError, resetAttempted = false)
    if (action == CacheDbOpenRecoveryPolicy.Action.RESET_AND_RETRY) {
        val retryError = try {
            runCatching(deleteFiles)
            val fresh = openInitialised(openFile, initialise)
            report(CacheDbOpenOutcome.RESET_OK, code)
            return fresh
        } catch (t: Throwable) {
            t
        }
        action = CacheDbOpenRecoveryPolicy.decide(retryError, resetAttempted = true)
        if (action == CacheDbOpenRecoveryPolicy.Action.RETHROW) throw retryError
    }
    if (action == CacheDbOpenRecoveryPolicy.Action.FALL_BACK_TO_MEMORY) {
        val memory = openInitialised(openInMemory, initialise)
        report(CacheDbOpenOutcome.MEMORY_FALLBACK, code)
        return memory
    }
    throw firstError
}

private fun openInitialised(open: () -> SQLiteConnection, initialise: (SQLiteConnection) -> Unit): SQLiteConnection {
    val connection = open()
    try {
        initialise(connection)
    } catch (t: Throwable) {
        runCatching { connection.close() }
        throw t
    }
    return connection
}
