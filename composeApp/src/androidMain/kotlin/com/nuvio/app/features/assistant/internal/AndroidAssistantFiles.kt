package com.nuvio.app.features.assistant.internal

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.io.IOException

/**
 * Small private text files for the assistant's chats and choices: `filesDir/assistant/`, app-private, excluded from
 * backup (`allowBackup=false`), written with [AtomicFile] (a crash never leaves half a file).
 */
internal class AndroidPrivateTextFiles(context: Context) : PrivateTextFiles {
    private val dir = File(context.applicationContext.filesDir, "assistant")

    override fun read(name: String): String? {
        val file = AtomicFile(File(dir, name))
        if (!file.baseFile.exists()) return null
        return file.readFully().toString(Charsets.UTF_8)
    }

    override fun write(name: String, text: String) {
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("cannot create the assistant folder")
        val file = AtomicFile(File(dir, name))
        val out = file.startWrite()
        try {
            out.write(text.toByteArray(Charsets.UTF_8))
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }

    override fun delete(name: String) {
        AtomicFile(File(dir, name)).delete()
    }
}
