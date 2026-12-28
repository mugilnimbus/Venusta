package com.venusta.app.data

import java.io.File
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The history of scanned photos: real files and a real AES-GCM cipher. */
class ScannedPhotosTest {
    @get:Rule val folder = TemporaryFolder()
    private val cipher = JvmAesGcmCipher()
    private val jpeg = "a receipt".toByteArray()
    private fun open() = ScannedPhotos(FolderAttachmentFiles(folder.root), cipher)
    private fun ScannedPhotos.ids() = all.value.map { it.id }

    @Test fun `the history is still there after a restart, newest first`() = runBlocking {
        open().run { add(ScannedPhoto("old", 1), jpeg); add(ScannedPhoto("new", 2), jpeg); describe("old", "Corner Market", 20_000, 1_760, "EUR") }
        val restarted = open().apply { load() }
        assertEquals(listOf(ScannedPhoto("new", 2), ScannedPhoto("old", 1, "Corner Market", 20_000, 1_760, "EUR")), restarted.all.value)
        assertArrayEquals(jpeg, restarted.jpeg("old"))
    }

    @Test fun `neither a photo nor its shop can be read from the files`() = runBlocking {
        open().run { add(ScannedPhoto("one", 1), jpeg); describe("one", "Corner Market", 20_000, 1_760, "EUR") }
        val stored = folder.root.listFiles()!!.joinToString { it.name + it.readText() }
        assertFalse(Base64.getEncoder().encodeToString(jpeg) in stored)
        assertFalse("Corner Market" in stored)
    }

    @Test fun `a deleted photo leaves the history and the phone`() = runBlocking {
        val photos = open().apply { add(ScannedPhoto("keep", 1), jpeg); add(ScannedPhoto("drop", 2), jpeg); delete("drop") }
        // A scan that ends after the user deleted its photo must not bring it back.
        photos.describe("drop", "Corner Market", 20_000, 1_760, "EUR")
        assertEquals(listOf("keep"), photos.ids())
        assertNull(photos.jpeg("drop"))
        assertFalse(File(folder.root, "drop").exists())
    }

    @Test fun `erasing the app data leaves no file`() = runBlocking {
        open().run { add(ScannedPhoto("one", 1), jpeg); clear(); assertTrue(all.value.isEmpty()) }
        assertTrue(folder.root.listFiles().isNullOrEmpty())
        assertTrue(open().apply { load() }.ids().isEmpty())
    }
}
