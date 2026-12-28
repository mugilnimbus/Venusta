package com.venusta.app.data

import android.content.Context
import java.io.File
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** What the history shows for one photo. [merchant] is empty when nothing could be read. */
@Serializable
data class ScannedPhoto(
    val id: String, val takenAtMillis: Long,
    val merchant: String = "", val epochDay: Long? = null, val totalMinor: Long = 0, val currencyCode: String = ""
)

/**
 * The photos of scanned invoices, from the chat and from Scan an invoice. Each is encrypted in the private storage
 * of the app: no gallery shows it, and it is never synced. It stays until the user deletes it or erases the app data.
 */
class ScannedPhotos internal constructor(private val files: AttachmentFiles, private val cipher: RecordCipher) {
    constructor(context: Context) : this(FolderAttachmentFiles(File(context.filesDir, "scanned-photos")), LocalCipher())

    private val access = Mutex()
    private var loaded = false
    private val _all = MutableStateFlow<List<ScannedPhoto>>(emptyList())
    /** Newest first. Empty until [load]. */
    val all: StateFlow<List<ScannedPhoto>> = _all.asStateFlow()

    suspend fun load() = exclusively { }

    suspend fun add(photo: ScannedPhoto, jpeg: ByteArray) = exclusively {
        files.write(photo.id, cipher.encrypt(Base64.getEncoder().encodeToString(jpeg)))
        saveList(listOf(photo) + _all.value)
    }

    /** Fills in what was read from the photo [id]. Nothing happens when that photo is gone. */
    suspend fun describe(id: String, merchant: String, epochDay: Long, totalMinor: Long, currencyCode: String) = exclusively {
        if (_all.value.any { it.id == id }) saveList(_all.value.map {
            if (it.id == id) it.copy(merchant = merchant, epochDay = epochDay, totalMinor = totalMinor, currencyCode = currencyCode) else it
        })
    }

    /** The photo as a JPEG, or null when it is gone or cannot be read. */
    suspend fun jpeg(id: String): ByteArray? = exclusively { read(id)?.let(Base64.getDecoder()::decode) }

    suspend fun delete(id: String) = exclusively {
        saveList(_all.value.filterNot { it.id == id })
        files.delete(id)
    }

    suspend fun clear() = exclusively {
        files.list().forEach(files::delete)
        _all.value = emptyList()
    }

    private suspend fun <T> exclusively(action: () -> T): T = withContext(Dispatchers.IO) {
        access.withLock {
            if (!loaded) {
                _all.value = read(LIST)?.let { Json.decodeFromString<List<ScannedPhoto>>(it) }.orEmpty()
                loaded = true
            }
            action()
        }
    }

    private fun saveList(photos: List<ScannedPhoto>) {
        files.write(LIST, cipher.encrypt(Json.encodeToString(photos)))
        _all.value = photos
    }

    private fun read(name: String): String? = files.read(name)?.let { runCatching { cipher.decrypt(it) }.getOrNull() }

    private companion object { const val LIST = "list" }
}
