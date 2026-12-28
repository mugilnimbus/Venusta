package com.venusta.spike.keystore

import android.app.Activity
import android.os.Bundle
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import android.widget.TextView
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

/**
 * Times AES-GCM row decrypts two ways, on a payload the size of one ledger record (about 400 bytes):
 * 1. Like Venusta's LocalCipher today: an Android Keystore key, looked up for every call.
 * 2. Envelope encryption: a software AES-256 data key in memory (the Keystore key would only wrap it once).
 * Results go to logcat with tag KeystoreTiming and to the screen.
 */
class TimingActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val view = TextView(this).apply { text = "Running…"; setPadding(48, 96, 48, 48) }
        setContentView(view)
        thread(name = "timing") {
            val report = runCatching { measure() }.getOrElse { "FAILED ${it.javaClass.simpleName}: ${it.message}" }
            Log.i(TAG, report)
            runOnUiThread { view.text = report }
        }
    }

    private fun measure(): String {
        val plain = ByteArray(PAYLOAD_BYTES).also(SecureRandom()::nextBytes)
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!keyStore.containsAlias(ALIAS)) {
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build())
                generateKey()
            }
        }
        fun keystoreKey() = keyStore.getKey(ALIAS, null) as SecretKey
        val software = SecretKeySpec(ByteArray(32).also(SecureRandom()::nextBytes), "AES")

        fun encrypt(key: SecretKey): ByteArray {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            if (key is SecretKeySpec) c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, ByteArray(12).also(SecureRandom()::nextBytes)))
            else c.init(Cipher.ENCRYPT_MODE, key)
            return c.iv + c.doFinal(plain)
        }
        fun decrypt(key: SecretKey, packed: ByteArray) {
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, packed.copyOfRange(0, 12)))
            c.doFinal(packed, 12, packed.size - 12)
        }

        val ksCipher = List(ROWS) { encrypt(keystoreKey()) }
        val swCipher = List(ROWS) { encrypt(software) }
        repeat(WARMUP) { decrypt(keystoreKey(), ksCipher[it]); decrypt(software, swCipher[it]) }

        val lines = mutableListOf("rows=$ROWS payload=$PAYLOAD_BYTES B")
        repeat(RUNS) { run ->
            var t = System.nanoTime()
            ksCipher.forEach { decrypt(keystoreKey(), it) }
            val ksMs = (System.nanoTime() - t) / 1e6
            t = System.nanoTime()
            swCipher.forEach { decrypt(software, it) }
            val swMs = (System.nanoTime() - t) / 1e6
            t = System.nanoTime()
            repeat(ROWS) { encrypt(keystoreKey()) }
            val ksEncMs = (System.nanoTime() - t) / 1e6
            lines += "run=$run keystore_decrypt_ms=%.1f (%.3f ms/row) software_decrypt_ms=%.1f (%.4f ms/row) keystore_encrypt_ms=%.1f"
                .format(ksMs, ksMs / ROWS, swMs, swMs / ROWS, ksEncMs)
        }
        return lines.joinToString("\n")
    }

    private companion object {
        const val TAG = "KeystoreTiming"
        const val ALIAS = "spike-keystore-timing"
        const val ROWS = 1_000
        const val WARMUP = 50
        const val RUNS = 5
        const val PAYLOAD_BYTES = 400
    }
}
