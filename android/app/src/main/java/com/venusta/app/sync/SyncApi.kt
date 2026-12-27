package com.venusta.app.sync

import com.venusta.app.BuildConfig
import com.venusta.app.data.AcceptInviteResponse
import com.venusta.app.data.AccountDeletionResponse
import com.venusta.app.data.ApiError
import com.venusta.app.data.InviteResponse
import com.venusta.app.data.SyncBootstrapResponse
import com.venusta.app.data.SyncOperation
import com.venusta.app.data.SyncPullResponse
import com.venusta.app.data.SyncPushRequest
import com.venusta.app.data.SyncPushResponse
import com.venusta.app.data.TokenResponse
import com.venusta.app.data.UserResponse
import com.venusta.app.data.UsernameAvailabilityResponse
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** A refused or failed request. [requestId] is the server's ID for it (Issue #17), shown so a user can report it. */
class ApiException(val statusCode: Int, message: String, val requestId: String? = null) :
    Exception(if (statusCode >= 500 && requestId != null) "$message (reference $requestId)" else message)

class SyncApi(serverUrl: String) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val serverUrl = normalizeServerBaseUrl(serverUrl, BuildConfig.DEBUG)

    suspend fun register(invite: String, username: String, displayName: String, password: String): TokenResponse =
        decode(post("/v1/auth/register", json.encodeToString(RegisterBody(invite, username, displayName, password))))

    /** A group guest account on this server, joined to the group of [groupInviteCode] (ADR 0011). */
    suspend fun registerGuest(groupInviteCode: String, username: String, displayName: String, password: String): TokenResponse =
        decode(post("/v1/auth/register-guest", json.encodeToString(GuestBody(groupInviteCode, username, displayName, password))))

    suspend fun login(username: String, password: String): TokenResponse =
        decode(post("/v1/auth/login", json.encodeToString(LoginBody(username, password))))

    suspend fun usernameAvailability(username: String): UsernameAvailabilityResponse =
        decode(getPublic("/v1/auth/username-availability?username=${URLEncoder.encode(username.trim(), StandardCharsets.UTF_8.name())}"))

    suspend fun updateProfile(accessToken: String, displayName: String): UserResponse =
        decode(post("/v1/me/profile", json.encodeToString(UpdateProfileBody(displayName)), accessToken))

    suspend fun createRegistrationInvite(accessToken: String): InviteResponse =
        decode(post("/v1/registration-invites", "{\"expiresInHours\":24}", accessToken))

    suspend fun deleteAccount(accessToken: String, username: String, password: String, mode: String): AccountDeletionResponse =
        decode(request("DELETE", "/v1/me/account", json.encodeToString(DeleteAccountBody(username, password, mode)), accessToken))

    suspend fun refresh(refreshToken: String): TokenResponse =
        decode(post("/v1/auth/refresh", json.encodeToString(RefreshBody(refreshToken))))

    suspend fun logout(accessToken: String) { post("/v1/auth/logout", "{}", accessToken) }

    suspend fun push(accessToken: String, operations: List<SyncOperation>): SyncPushResponse =
        decode(post("/v1/sync/push", json.encodeToString(SyncPushRequest(operations)), accessToken))

    suspend fun pull(accessToken: String, after: Long): SyncPullResponse =
        decode(get("/v1/sync/pull?after=$after&limit=200", accessToken))

    suspend fun bootstrap(accessToken: String, after: Long = 0): SyncBootstrapResponse =
        decode(get("/v1/sync/bootstrap?after=$after&limit=200", accessToken))

    /** Server alerts for the server owner's account; empty for everyone else (Issue #18). */
    suspend fun serverAlerts(accessToken: String): ServerAlertsResponse = decode(get("/v1/server/alerts", accessToken))

    suspend fun acceptGroupInvite(accessToken: String, code: String): AcceptInviteResponse =
        decode(post("/v1/group-invites/accept", json.encodeToString(AcceptInviteBody(code)), accessToken))

    suspend fun createGroupInvite(accessToken: String, groupId: String): InviteResponse =
        decode(post("/v1/groups/$groupId/invites", "{}", accessToken))

    private suspend fun get(path: String, token: String): String = request("GET", path, null, token)
    private suspend fun getPublic(path: String): String = request("GET", path, null, null)
    private suspend fun post(path: String, body: String, token: String? = null): String = request("POST", path, body, token)

    private suspend fun request(method: String, path: String, body: String?, token: String?): String = withContext(Dispatchers.IO) {
        val bodyBytes = body?.encodeToByteArray()
        // Issue #17: one ID for this request, in the server's log lines and in any error shown here.
        val requestId = "phone-" + java.util.UUID.randomUUID().toString()
        require(bodyBytes == null || bodyBytes.size <= MAX_REQUEST_BYTES) { "This sync batch is larger than 24 MB" }
        val connection = (URL(serverUrl + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 8_000
            readTimeout = 15_000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("X-Request-ID", requestId)
            if (token != null) setRequestProperty("Authorization", "Bearer $token")
            if (bodyBytes != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setFixedLengthStreamingMode(bodyBytes.size)
                outputStream.use { it.write(bodyBytes) }
            }
        }
        val status = connection.responseCode
        val raw = (if (status in 200..299) connection.inputStream else connection.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
        val answeredId = connection.getHeaderField("X-Request-ID")
        connection.disconnect()
        if (status !in 200..299) {
            val message = runCatching { json.decodeFromString<ApiError>(raw).message }.getOrDefault("Server returned $status")
            throw ApiException(status, message, answeredId ?: requestId)
        }
        raw
    }

    private inline fun <reified T> decode(raw: String): T = json.decodeFromString(raw)

    @kotlinx.serialization.Serializable private data class RegisterBody(
        val inviteCode: String, val username: String, val displayName: String, val password: String, val deviceName: String = "Android phone"
    )
    @kotlinx.serialization.Serializable private data class GuestBody(
        val groupInviteCode: String, val username: String, val displayName: String, val password: String, val deviceName: String = "Android phone"
    )
    @kotlinx.serialization.Serializable private data class LoginBody(val username: String, val password: String, val deviceName: String = "Android phone")
    @kotlinx.serialization.Serializable private data class RefreshBody(val refreshToken: String)
    @kotlinx.serialization.Serializable private data class UpdateProfileBody(val displayName: String)
    @kotlinx.serialization.Serializable private data class DeleteAccountBody(val username: String, val password: String, val mode: String)
    @kotlinx.serialization.Serializable private data class AcceptInviteBody(val code: String)

    private companion object { const val MAX_REQUEST_BYTES = 24 * 1024 * 1024 }
}

internal fun normalizeServerBaseUrl(raw: String, allowLocalDebugHttp: Boolean): String {
    val value = raw.trim().trimEnd('/')
    val uri = runCatching { URI(value) }.getOrElse { throw IllegalArgumentException("Enter a valid server address") }
    require(uri.userInfo == null && uri.query == null && uri.fragment == null && (uri.path.isNullOrEmpty() || uri.path == "/")) {
        "Enter only the server address without credentials, a path, query, or fragment"
    }
    require(!uri.host.isNullOrBlank() && uri.port in -1..65535) { "Enter a complete server address" }
    val localDebugHost = uri.host.lowercase() in setOf("localhost", "127.0.0.1", "10.0.2.2")
    require(uri.scheme.equals("https", true) ||
        (allowLocalDebugHttp && uri.scheme.equals("http", true) && localDebugHost)) {
        "Use an HTTPS server address. HTTP is allowed only for local debug testing."
    }
    return URI(uri.scheme.lowercase(), null, uri.host.lowercase(), uri.port, null, null, null).toString().trimEnd('/')
}

@kotlinx.serialization.Serializable data class ServerAlert(val kind: String, val message: String)
@kotlinx.serialization.Serializable data class ServerAlertsResponse(val alerts: List<ServerAlert> = emptyList())
