package com.nuvio.app.features.assistant.internal

import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSFileManager
import platform.Foundation.NSString
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSNumber
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.create
import platform.Foundation.numberWithBool
import platform.Foundation.writeToFile

/**
 * Small private text files for the assistant's chats and choices, in [directory] (the caller picks the folder: iPhone
 * uses Application Support; Apple TV may only write to Caches). The folder is excluded from iCloud and device backups
 * (D41: chats are never part of a backup), writes are atomic (a crash never leaves half a file).
 */
@OptIn(ExperimentalForeignApi::class)
internal class IosPrivateTextFiles(private val directory: String) : PrivateTextFiles {
    private val manager = NSFileManager.defaultManager

    private fun path(name: String) = "$directory/$name"

    override fun read(name: String): String? {
        val p = path(name)
        if (!manager.fileExistsAtPath(p)) return null
        return NSString.stringWithContentsOfFile(p, encoding = NSUTF8StringEncoding, error = null)
            ?: throw IllegalStateException("unreadable file")
    }

    override fun write(name: String, text: String) {
        ensureDirectory()
        val ok = NSString.create(string = text).writeToFile(path(name), atomically = true, encoding = NSUTF8StringEncoding, error = null)
        check(ok) { "could not write the file" }
    }

    override fun delete(name: String) {
        val p = path(name)
        if (manager.fileExistsAtPath(p)) check(manager.removeItemAtPath(p, error = null)) { "could not delete the file" }
    }

    private fun ensureDirectory() {
        if (manager.fileExistsAtPath(directory)) return
        manager.createDirectoryAtPath(directory, withIntermediateDirectories = true, attributes = null, error = null)
        NSURL.fileURLWithPath(directory).setResourceValue(NSNumber.numberWithBool(true), forKey = NSURLIsExcludedFromBackupKey, error = null)
    }
}
