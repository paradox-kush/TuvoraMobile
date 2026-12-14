package com.nuvio.app.core.diagnostics

import com.nuvio.app.core.diag.NativePlayerBlackBoxPolicy
import com.nuvio.app.core.diag.NativePlayerFacts
import io.sentry.Sentry
import java.io.File
import java.io.FileOutputStream

/**
 * TUVORA-ANDROID-TV-R — the Android half of the native-player black box ([NativePlayerBlackBoxPolicy]); twin of
 * NuvioTV's `core.diagnostics.NativePlayerBlackBox`.
 *
 * - [record] is called from mpv's log observer, which runs on libmpv-android's native `event_thread`
 *   (libplayer.so attaches it to the JVM and calls `MPV.logMessage` -> `MPVSession.logMessage` -> each
 *   observer, synchronously). Never the main thread. Each kept line (errors only, so rare) rewrites the ring
 *   to a tiny file in no-backup storage and fsyncs it, because Sentry's persisted scope is written
 *   asynchronously and a line logged just before `abort()` would be lost there. At most
 *   [NativePlayerBlackBoxPolicy.MAX_WRITES_PER_SECOND] writes a second.
 * - [noteFacts] sets the `native_player` scope context (closed codes); Sentry persists it, and the next
 *   launch's tombstone event is backfilled with it. [clearFacts] removes it when the player is released.
 * - The previous run's box is moved aside the first time either side needs it (never on Main: the first
 *   reader is mpv's event thread or Sentry's executor), and [NativePlayerBlackBoxEventProcessor] reads it
 *   into the next tombstone event.
 *
 * Writes only while crash reporting is on ([setEnabled]); the file never leaves the device otherwise.
 */
object NativePlayerBlackBox {
    private const val CURRENT_NAME = "native_player_blackbox.txt"
    private const val PREVIOUS_NAME = "native_player_blackbox.prev.txt"
    private const val TMP_NAME = "native_player_blackbox.tmp"
    const val CONTEXT_FACTS = "native_player"

    private val lock = Any()
    private val ring = NativePlayerBlackBoxPolicy.Ring()
    private val limiter = NativePlayerBlackBoxPolicy.WriteLimiter()
    @Volatile private var dirProvider: (() -> File)? = null
    private var dir: File? = null
    private var rotated = false
    @Volatile private var enabled = false
    private var pendingWrite = false
    @Volatile private var facts: NativePlayerFacts? = null

    /** Process start, any thread: no I/O here (the directory is resolved on first use). */
    fun install(directory: () -> File) {
        dirProvider = directory
    }

    /** The previous run's box: what a crash reported at this launch is matched against. Off Main. */
    fun crashRunFile(): File? = synchronized(lock) { rotatedDir()?.let { File(it, PREVIOUS_NAME) } }

    /** Once per process: last run's box becomes the crash-run box; one older than a day is deleted. Under [lock]. */
    private fun rotatedDir(nowMs: Long = System.currentTimeMillis()): File? {
        if (rotated) return dir
        val directory = runCatching { dirProvider?.invoke() }.getOrNull() ?: return null
        rotated = true
        dir = directory
        runCatching {
            val current = File(directory, CURRENT_NAME)
            val previous = File(directory, PREVIOUS_NAME)
            if (current.exists()) {
                previous.delete()
                current.renameTo(previous)
            }
            if (previous.exists()) {
                val writtenAt = NativePlayerBlackBoxPolicy.parse(previous.readText())?.writtenAtMs
                if (writtenAt == null || NativePlayerBlackBoxPolicy.isStale(nowMs, writtenAt)) previous.delete()
            }
            File(directory, TMP_NAME).delete()
        }
        return directory
    }

    fun setEnabled(on: Boolean) {
        enabled = on
        if (on) return
        synchronized(lock) {
            ring.clear()
            // Nothing was written this run until the box was first used: no file I/O on the caller's thread then.
            if (rotated) dir?.let { d -> runCatching { File(d, CURRENT_NAME).delete() } }
        }
    }

    /** mpv log observer hook; mpv's event thread. Cheap for every line that is not kept. */
    fun record(prefix: String, level: Int, text: String) {
        if (!enabled) return
        val line = NativePlayerBlackBoxPolicy.sanitize(prefix, level, text) ?: return
        synchronized(lock) {
            val directory = rotatedDir() ?: return
            ring.add(line)
            val now = System.currentTimeMillis()
            if (!limiter.tryAcquire(now)) {
                pendingWrite = true
                return
            }
            pendingWrite = false
            write(directory, NativePlayerBlackBoxPolicy.serialize(now, ring.snapshot()))
        }
    }

    /** Sets the `native_player` context when what is playing changed. Closed codes only. */
    fun noteFacts(next: NativePlayerFacts) {
        if (!enabled || next == facts) return
        facts = next
        runCatching { Sentry.configureScope { it.setContexts(CONTEXT_FACTS, next.toContext()) } }
    }

    /** The current facts with [update] applied (a late codec, height or decoder). */
    fun updateFacts(update: (NativePlayerFacts) -> NativePlayerFacts) {
        noteFacts(update(facts ?: NativePlayerFacts()))
    }

    /** The player was released: the context no longer describes anything. */
    fun clearFacts() {
        if (facts == null) return
        facts = null
        runCatching { Sentry.configureScope { it.removeContexts(CONTEXT_FACTS) } }
        synchronized(lock) {
            if (pendingWrite && rotated) {
                pendingWrite = false
                dir?.let { write(it, NativePlayerBlackBoxPolicy.serialize(System.currentTimeMillis(), ring.snapshot())) }
            }
        }
    }

    private fun write(directory: File, blob: String) {
        runCatching {
            val tmp = File(directory, TMP_NAME)
            FileOutputStream(tmp).use { out ->
                out.write(blob.toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
            tmp.renameTo(File(directory, CURRENT_NAME))
        }
    }
}
