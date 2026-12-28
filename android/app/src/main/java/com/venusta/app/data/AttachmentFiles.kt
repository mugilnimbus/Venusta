package com.venusta.app.data

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** A folder of encrypted values that are too large for a row: attachment data, large records and scanned photos. */
internal interface AttachmentFiles {
    fun write(name: String, ciphertext: String)
    fun read(name: String): String?
    fun delete(name: String)
    fun list(): Set<String>
}

/** Stores each value in its own file in [folder] (in the app's private storage). Writes are atomic. */
internal class FolderAttachmentFiles(private val folder: File) : AttachmentFiles {
    override fun write(name: String, ciphertext: String) {
        checkName(name)
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Cannot create the attachment folder")
        val temporary = File(folder, "$name$TEMPORARY_SUFFIX")
        FileOutputStream(temporary).use { stream ->
            stream.write(ciphertext.toByteArray(Charsets.UTF_8))
            stream.fd.sync()
        }
        try {
            Files.move(temporary.toPath(), File(folder, name).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (error: IOException) {
            temporary.delete()
            throw IOException("Cannot store an attachment file", error)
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
