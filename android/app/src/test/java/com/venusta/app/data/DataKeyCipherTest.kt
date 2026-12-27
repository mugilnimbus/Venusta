package com.venusta.app.data

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DataKeyCipherTest {
    private val keystore = CountingKeyCipher()
    private val slot = MemorySlot()

    @Test fun `a row round trips and uses the keystore only to wrap the key`() {
        val cipher = DataKeyCipher(keystore, slot)
        val rows = List(1_000) { "row $it with note ✓" }
        val sealed = rows.map(cipher::encrypt)
        assertEquals(rows, sealed.map(cipher::decrypt))
        assertTrue(sealed.all { it.startsWith("k1:") })
        assertEquals("one Keystore call wraps the new key", 1, keystore.calls)
    }

    @Test fun `the same ciphertext never repeats and holds no plaintext`() {
        val cipher = DataKeyCipher(keystore, slot)
        val a = cipher.encrypt("MARKERQX 12345")
        val b = cipher.encrypt("MARKERQX 12345")
        assertNotEquals(a, b)
        assertFalse(a.contains("MARKERQX"))
    }

    @Test fun `a new run unwraps the saved key once and reads earlier rows`() {
        val sealed = DataKeyCipher(keystore, slot).encrypt("kept")
        val callsBefore = keystore.calls
        val nextRun = DataKeyCipher(keystore, slot)
        assertEquals("kept", nextRun.decrypt(sealed))
        assertEquals("kept", nextRun.decrypt(sealed))
        assertEquals("one unwrap per run", callsBefore + 1, keystore.calls)
    }

    @Test fun `a row written with the keystore key directly still decrypts`() {
        val older = keystore.encrypt("older row")
        assertEquals("older row", DataKeyCipher(keystore, slot).decrypt(older))
    }

    @Test fun `an unreadable saved key throws and is never replaced by an encrypt`() {
        slot.write("not a wrapped key")
        val cipher = DataKeyCipher(keystore, slot)
        assertThrows(Exception::class.java) { cipher.encrypt("x") }
        assertThrows(Exception::class.java) { cipher.decrypt("k1:AAAAAAAAAAAAAAAAAAAAAAAA") }
        assertEquals("the saved key stays as it was", "not a wrapped key", slot.read())
    }

    @Test fun `erase or restore replaces only an unreadable key`() {
        val good = DataKeyCipher(keystore, slot)
        val sealed = good.encrypt("kept")
        val saved = slot.read()
        assertFalse(good.replaceUnreadableKey())
        assertEquals(saved, slot.read())
        assertEquals("kept", good.decrypt(sealed))

        slot.write("broken")
        val locked = DataKeyCipher(keystore, slot)
        assertTrue(locked.replaceUnreadableKey())
        assertNotEquals("broken", slot.read())
        assertEquals("fresh", DataKeyCipher(keystore, slot).decrypt(locked.encrypt("fresh")))
    }

    @Test fun `a key that does not read back is not used`() {
        val lossy = object : KeySlot {
            override fun read(): String? = null
            override fun write(wrapped: String) = Unit
        }
        assertThrows(IllegalStateException::class.java) { DataKeyCipher(keystore, lossy).encrypt("x") }
    }

    private class MemorySlot : KeySlot {
        private var value: String? = null
        override fun read(): String? = value
        override fun write(wrapped: String) { value = wrapped }
    }

    /** Stands in for the Keystore key and counts its calls. */
    private class CountingKeyCipher : RecordCipher {
        private val key = SecretKeySpec(ByteArray(32) { (it * 5 + 1).toByte() }, "AES")
        private val random = SecureRandom()
        var calls = 0

        override fun encrypt(plain: String): String {
            calls++
            val iv = ByteArray(12).also(random::nextBytes)
            val aes = Cipher.getInstance("AES/GCM/NoPadding")
            aes.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
            return Base64.getEncoder().encodeToString(iv + aes.doFinal(plain.toByteArray()))
        }

        override fun decrypt(cipher: String): String {
            calls++
            val packed = Base64.getDecoder().decode(cipher)
            val aes = Cipher.getInstance("AES/GCM/NoPadding")
            aes.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, packed.copyOfRange(0, 12)))
            return aes.doFinal(packed.copyOfRange(12, packed.size)).toString(Charsets.UTF_8)
        }
    }
}
