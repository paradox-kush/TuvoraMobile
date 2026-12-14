package com.nuvio.app.features.iptv.content

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import com.nuvio.app.core.storage.AppleDataDirectory
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSFileManager

internal actual object IptvContentDbDriver {

    /** SQLite's companion files: whatever a crashed or torn session left beside the database goes with it. */
    private val SIDE_SUFFIXES = listOf("", "-wal", "-shm", "-journal")

    private fun path(): String = "${AppleDataDirectory.databases()}/iptv_content.db"

    @OptIn(ExperimentalForeignApi::class)
    actual fun openConnection(): SQLiteConnection {
        // BundledSQLiteDriver compiles SQLite in — no system libsqlite3 dependency.
        return BundledSQLiteDriver().open(path())
    }

    @OptIn(ExperimentalForeignApi::class)
    actual fun deleteDatabaseFiles() {
        runCatching {
            val db = path()
            val files = NSFileManager.defaultManager
            for (suffix in SIDE_SUFFIXES) {
                val p = db + suffix
                if (files.fileExistsAtPath(p)) files.removeItemAtPath(p, error = null)
            }
        }
    }

    actual fun openInMemory(): SQLiteConnection = BundledSQLiteDriver().open(":memory:")
}
