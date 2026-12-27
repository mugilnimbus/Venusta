package com.venusta.app.data

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Encrypts like the app does, without the Android Keystore, which only a phone has. */
internal class JvmAesGcmCipher : RecordCipher {
    private val key = SecretKeySpec(ByteArray(32) { (it * 7 + 3).toByte() }, "AES")
    private val random = SecureRandom()

    override fun encrypt(plain: String): String {
        val iv = ByteArray(12).also(random::nextBytes)
        val aes = Cipher.getInstance("AES/GCM/NoPadding")
        aes.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        return Base64.getEncoder().encodeToString(iv + aes.doFinal(plain.toByteArray(Charsets.UTF_8)))
    }

    override fun decrypt(cipher: String): String {
        val packed = Base64.getDecoder().decode(cipher)
        require(packed.size > 12) { "ciphertext too short" }
        val aes = Cipher.getInstance("AES/GCM/NoPadding")
        aes.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, packed.copyOfRange(0, 12)))
        return aes.doFinal(packed.copyOfRange(12, packed.size)).toString(Charsets.UTF_8)
    }
}
