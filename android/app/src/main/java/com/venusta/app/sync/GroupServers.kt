package com.venusta.app.sync

import android.annotation.SuppressLint
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.venusta.app.data.PendingOperation
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * A group guest account on another person's server (ADR 0011). It syncs only the groups that server hosts;
 * every personal record stays on this phone and on the user's own server, if any.
 */
@Serializable
data class GroupServer(
    val serverUrl: String,
    val session: StoredSession,
    /** The last change pulled from this server. */
    val cursor: Long = 0,
    /** The groups this server hosts for this phone; their changes go only to this server. */
    val groupIds: Set<String> = emptySet()
)

/** The group servers, encrypted with their own Keystore key, like the main session. */
@SuppressLint("ApplySharedPref") // A rotated refresh token must be durable before it is used.
class GroupServerStore(context: Context) {
    private val preferences = context.getSharedPreferences("venusta_group_servers", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(GroupServer.serializer())

    @Synchronized
    fun all(): List<GroupServer> {
        val encoded = preferences.getString(KEY_SERVERS, null) ?: return emptyList()
        return runCatching {
            val bytes = Base64.decode(encoded, Base64.NO_WRAP)
            val ivLength = bytes.first().toInt()
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes.copyOfRange(1, 1 + ivLength)))
            json.decodeFromString(serializer, cipher.doFinal(bytes.copyOfRange(1 + ivLength, bytes.size)).decodeToString())
        }.getOrDefault(emptyList())
    }

    fun find(serverUrl: String): GroupServer? = all().firstOrNull { it.serverUrl == normalizeServerUrl(serverUrl) }

    @Synchronized
    fun upsert(server: GroupServer) = write(listOf(server) + all().filterNot { it.serverUrl == server.serverUrl })

    @Synchronized
    fun remove(serverUrl: String) = write(all().filterNot { it.serverUrl == normalizeServerUrl(serverUrl) })

    /** Every group ID that a group server hosts. */
    fun hostedGroupIds(): Set<String> = all().flatMapTo(hashSetOf()) { it.groupIds }

    private fun write(servers: List<GroupServer>) {
        if (servers.isEmpty()) {
            preferences.edit().remove(KEY_SERVERS).commit()
            return
        }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = cipher.doFinal(json.encodeToString(serializer, servers).encodeToByteArray())
        preferences.edit().putString(KEY_SERVERS, Base64.encodeToString(byteArrayOf(cipher.iv.size.toByte()) + cipher.iv + encrypted, Base64.NO_WRAP)).commit()
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build())
            generateKey()
        }
    }

    private companion object {
        const val KEY_SERVERS = "servers"
        const val KEY_ALIAS = "venusta_group_servers_v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}

fun normalizeServerUrl(value: String): String = value.trim().trimEnd('/')

/** Pending changes that belong to [server]: the group records of the groups it hosts. */
internal fun pendingForServer(pending: List<PendingOperation>, groupIds: Set<String>) =
    pending.filter { it.scopeType.equals("GROUP", true) && it.scopeId in groupIds }

/** Pending changes for the main server: everything except the groups that group servers host. */
internal fun pendingForMain(pending: List<PendingOperation>, hostedElsewhere: Set<String>) =
    if (hostedElsewhere.isEmpty()) pending else pending.filterNot { it.scopeType.equals("GROUP", true) && it.scopeId in hostedElsewhere }
