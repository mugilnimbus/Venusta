package com.venusta.app.data

import com.venusta.app.assistant.matches
import java.io.File
import java.io.FileOutputStream

/** A folder of encrypted values that are too large for a row: attachment data and large records. */
internal interface AttachmentFiles {
    fun write(name: String, ciphertext: String)
    fun read(name: String): String?
    fun delete(name: String)
    fun list(): Set<String>
}

/** Stores each value in its own file in [folder] (the app uses filesDir/ledger-attachments/). Writes are atomic. */
internal class FolderAttachmentFiles(private val folder: File) : AttachmentFiles {
    override fun write(name: String, ciphertext: String) {
        checkName(name)
        if (!folder.isDirectory && !folder.mkdirs()) throw java.io.IOException("Cannot create the attachment folder")
        val temporary = File(folder, "$name$TEMPORARY_SUFFIX")
        FileOutputStream(temporary).use { stream ->
            stream.write(ciphertext.toByteArray(Charsets.UTF_8))
            stream.fd.sync()
        }
        if (!temporary.renameTo(File(folder, name))) {
            temporary.delete()
            throw java.io.IOException("Cannot store an attachment file")
        }
    }

    override fun read(name: String): String? {
        checkName(name)
        val file = File(folder, name)
        return if (file.isFile) file.readText(Charsets.UTF_8) else null
    }

    override fun delete(name: String) {
        checkName(name)
        File(folder, name).delete()
    }

    override fun list(): Set<String> = folder.listFiles()
        ?.filter { it.isFile && !it.name.endsWith(TEMPORARY_SUFFIX) }
        ?.map { it.name }
        ?.toSet()
        .orEmpty()

    private fun checkName(name: String) = require(NAME.matches(name)) { "Invalid attachment file name" }

    private companion object {
        const val TEMPORARY_SUFFIX = ".tmp"
        val NAME = Regex("[a-z0-9-]{1,96}")
    }
}
