package com.nuvio.app.features.iptv.content

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.AndroidSQLiteDriver
import java.io.File

internal actual object IptvContentDbDriver {
    private var dbPath: String? = null

    /** Host unit tests have no Context — they install a bundled in-memory driver here. */
    internal var openForTests: (() -> SQLiteConnection)? = null

    /** Host unit tests observe the reset here. While [openForTests] is set the real file is never touched. */
    internal var deleteForTests: (() -> Unit)? = null

    /** Host unit tests replace the in-memory fallback here (AndroidSQLiteDriver needs a device). */
    internal var openInMemoryForTests: (() -> SQLiteConnection)? = null

    /** Called once at app startup (MainActivity), like MatchDbDriver.initialize. */
    fun initialize(context: Context) {
        dbPath = context.getDatabasePath("iptv_content.db").also { it.parentFile?.mkdirs() }.absolutePath
    }

    actual fun openConnection(): SQLiteConnection =
        openForTests?.invoke()
            ?: AndroidSQLiteDriver().open(checkNotNull(dbPath) { "IptvContentDbDriver.initialize(context) not called" })

    /** The platform's own delete: removes the file and its -journal / -shm / -wal (and -mj*) companions. */
    actual fun deleteDatabaseFiles() {
        deleteForTests?.let { it(); return }
        if (openForTests != null) return
        val path = dbPath ?: return
        runCatching { SQLiteDatabase.deleteDatabase(File(path)) }
    }

    actual fun openInMemory(): SQLiteConnection =
        openInMemoryForTests?.invoke() ?: AndroidSQLiteDriver().open(":memory:")
}
