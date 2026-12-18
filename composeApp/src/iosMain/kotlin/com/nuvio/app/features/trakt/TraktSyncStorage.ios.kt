@file:OptIn(ExperimentalForeignApi::class)

package com.nuvio.app.features.trakt

import com.nuvio.app.core.storage.AppleDataDirectory
import com.nuvio.app.core.storage.ProfileScopedKey
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSFileManager
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUserDefaults
import platform.Foundation.create
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.writeToFile

/**
 * The Trakt snapshot, playback and episode mappings are files, not user defaults: tvOS caps an app's
 * defaults at about 1 MB, and a large Trakt history alone can pass that. Files sit in
 * [AppleDataDirectory.databases]: Application Support on iPhone/iPad; on Apple TV (tvosCore compiles
 * its own AppleDataDirectory) Caches, which tvOS may purge while the app is not running. That is
 * acceptable here: every value is a cache of Trakt's own data and is rebuilt by the next Trakt sync.
 * Values left in defaults by earlier builds move to a file on first read ([MigratingStringFileStore]).
 */
internal actual object TraktSyncStorage {
    private const val PAYLOAD_KEY = "trakt_sync_snapshot"
    private const val PLAYBACK_KEY = "trakt_sync_playback"
    private const val MAPPINGS_KEY = "trakt_episode_mappings"
    private const val DIRECTORY = "trakt"

    private val store = MigratingStringFileStore(AppleTraktFiles, UserDefaultsLegacy)

    actual fun loadPayload(profileId: Int): String? = store.load(ProfileScopedKey.of(PAYLOAD_KEY, profileId))

    actual fun savePayload(profileId: Int, payload: String) {
        store.save(ProfileScopedKey.of(PAYLOAD_KEY, profileId), payload)
        store.remove(ProfileScopedKey.of(PLAYBACK_KEY, profileId))
    }

    actual fun loadPlayback(profileId: Int): String? = store.load(ProfileScopedKey.of(PLAYBACK_KEY, profileId))

    actual fun savePlayback(profileId: Int, payload: String) {
        store.save(ProfileScopedKey.of(PLAYBACK_KEY, profileId), payload)
    }

    actual fun removeProfile(profileId: Int) {
        store.remove(ProfileScopedKey.of(PAYLOAD_KEY, profileId))
        store.remove(ProfileScopedKey.of(PLAYBACK_KEY, profileId))
        store.remove(ProfileScopedKey.of(MAPPINGS_KEY, profileId))
    }

    actual fun loadEpisodeMappings(profileId: Int): String? = store.load(ProfileScopedKey.of(MAPPINGS_KEY, profileId))

    actual fun saveEpisodeMappings(profileId: Int, payload: String) {
        store.save(ProfileScopedKey.of(MAPPINGS_KEY, profileId), payload)
    }

    private object AppleTraktFiles : StringFileBackend {
        private fun path(name: String): String {
            val directory = "${AppleDataDirectory.databases()}/$DIRECTORY"
            NSFileManager.defaultManager.createDirectoryAtPath(
                directory,
                withIntermediateDirectories = true,
                attributes = null,
                error = null,
            )
            return "$directory/$name.json"
        }

        override fun read(name: String): String? = runCatching {
            NSString.stringWithContentsOfFile(path(name), encoding = NSUTF8StringEncoding, error = null)
        }.getOrNull()

        override fun write(name: String, value: String): Boolean = runCatching {
            NSString.create(string = value).writeToFile(path(name), atomically = true, encoding = NSUTF8StringEncoding, error = null)
        }.getOrDefault(false)

        override fun delete(name: String) {
            runCatching { NSFileManager.defaultManager.removeItemAtPath(path(name), error = null) }
        }
    }

    private object UserDefaultsLegacy : LegacyStringBackend {
        override fun read(key: String): String? = NSUserDefaults.standardUserDefaults.stringForKey(key)
        override fun remove(key: String) = NSUserDefaults.standardUserDefaults.removeObjectForKey(key)
    }
}
