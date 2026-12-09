package com.venusta.app.data

import android.annotation.SuppressLint
import android.content.Context
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Where the wrapped data key is kept. */
internal interface KeySlot {
    fun read(): String?
    /** Must be durable when it returns. */
    fun write(wrapped: String)
}

/** The wrapped data key in its own private preferences file. Android backup is off for the app. */
internal class PreferencesKeySlot(context: Context) : KeySlot {
    private val preferences = context.getSharedPreferences("venusta_ledger_key", Context.MODE_PRIVATE)
    override fun read(): String? = preferences.getString(KEY, null)

    @SuppressLint("ApplySharedPref") // The key must be on disk before any row uses it.
    override fun write(wrapped: String) {
        check(preferences.edit().putString(KEY, wrapped).commit()) { "The ledger key could not be saved" }
    }

    private companion object {
        const val KEY = "wrapped_data_key_v1"
    }
}

/**
 * Envelope encryption for ledger rows (spike keystore-timing: a Keystore call costs about 12.5 ms on the test
 * phone, a software AES-GCM call about 0.015 ms).
 *
 * - One random AES-256 data key encrypts every row in the app. On disk it exists only wrapped (encrypted) by
 *   [keyCipher], the Android Keystore key. One Keystore call per app run unwraps it.
 * - A ciphertext from this cipher starts with `k1:`. Any other ciphertext was written with [keyCipher] directly
 *   and is decrypted by it, so older rows stay readable.
 * - A wrapped key that cannot be unwrapped throws, and no new key is made over it: the ledger then locks for
 *   recovery and is never reset. A new key is made only when the slot is empty.
 */
internal class DataKeyCipher(private val keyCipher: RecordCipher, private val slot: KeySlot) : RecordCipher {
    @Volatile private var key: SecretKeySpec? = null

    override fun encrypt(plain: String): String {
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val aes = Cipher.getInstance(TRANSFORMATION)
        aes.init(Cipher.ENCRYPT_MODE, dataKey(), GCMParameterSpec(TAG_BITS, iv))
        return PREFIX + Base64.getEncoder().encodeToString(iv + aes.doFinal(plain.toByteArray(Charsets.UTF_8)))
    }

    override fun decrypt(cipher: String): String {
        if (!cipher.startsWith(PREFIX)) return keyCipher.decrypt(cipher)
        val packed = Base64.getDecoder().decode(cipher.substring(PREFIX.length))
        require(packed.size > IV_BYTES) { "Encrypted local data is incomplete" }
        val aes = Cipher.getInstance(TRANSFORMATION)
        aes.init(Cipher.DECRYPT_MODE, dataKey(), GCMParameterSpec(TAG_BITS, packed, 0, IV_BYTES))
        return aes.doFinal(packed, IV_BYTES, packed.size - IV_BYTES).toString(Charsets.UTF_8)
    }

    /**
     * For Erase and Restore only, which replace every row: when the saved key cannot be unwrapped, makes a new one in
     * its place. Rows under the old key are unreadable anyway. Returns true when a new key was made.
     */
    @Synchronized
    fun replaceUnreadableKey(): Boolean {
        if (runCatching { dataKey() }.isSuccess) return false
        key = createKey()
        return true
    }

    private fun dataKey(): SecretKeySpec = key ?: synchronized(this) {
        key ?: loadOrCreate().also { key = it }
    }

    private fun loadOrCreate(): SecretKeySpec {
        slot.read()?.let { wrapped ->
            val bytes = Base64.getDecoder().decode(keyCipher.decrypt(wrapped))
            check(bytes.size == KEY_BYTES) { "The ledger key has the wrong length" }
            return SecretKeySpec(bytes, "AES")
        }
        return createKey()
    }

    private fun createKey(): SecretKeySpec {
        val bytes = ByteArray(KEY_BYTES).also(random::nextBytes)
        val wrapped = keyCipher.encrypt(Base64.getEncoder().encodeToString(bytes))
        slot.write(wrapped)
        // Use the key only when it reads back from the slot exactly.
        check(slot.read() == wrapped) { "The ledger key did not read back" }
        return SecretKeySpec(bytes, "AES")
    }

    private companion object {
        const val PREFIX = "k1:"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
        const val KEY_BYTES = 32
        val random = SecureRandom()
    }
}
