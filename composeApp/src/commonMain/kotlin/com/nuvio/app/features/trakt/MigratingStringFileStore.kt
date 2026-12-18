package com.nuvio.app.features.trakt

/** App-private text files, one per key. Platform-backed; `write` reports whether the file landed. */
internal interface StringFileBackend {
    fun read(name: String): String?
    fun write(name: String, value: String): Boolean
    fun delete(name: String)
}

/** Where values used to live (iOS / tvOS `NSUserDefaults`), read only to migrate them out. */
internal interface LegacyStringBackend {
    fun read(key: String): String?
    fun remove(key: String)
}

/**
 * A key/value store for payloads too big for user defaults (the Trakt snapshot: tvOS caps an app's
 * defaults at about 1 MB). Values live in files; a value still in the legacy store is moved to a file
 * the first time it is read, and removed from the legacy store only once the file is written. A write
 * that fails never falls back to the legacy store (that is the cap this exists to avoid) and never
 * deletes the only copy.
 */
internal class MigratingStringFileStore(
    private val files: StringFileBackend,
    private val legacy: LegacyStringBackend,
) {
    fun load(key: String): String? {
        files.read(key)?.let { return it }
        val legacyValue = legacy.read(key) ?: return null
        if (files.write(key, legacyValue)) legacy.remove(key)
        return legacyValue
    }

    fun save(key: String, value: String) {
        if (files.write(key, value)) legacy.remove(key)
    }

    fun remove(key: String) {
        files.delete(key)
        legacy.remove(key)
    }
}
