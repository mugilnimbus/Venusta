package com.venusta.app.ai

import android.content.Context
import com.venusta.app.sync.ApiException
import com.venusta.app.sync.SessionStore
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Speech to text on the user's own server (Whisper). The phone sends 16 kHz, 16-bit mono PCM; the server
 * returns the text and keeps neither.
 */
class ServerSpeechClient(context: Context) {
    private val appContext = context.applicationContext
    private val sessions = SessionStore(appContext)

    fun isConfigured(): Boolean = sessions.serverUrl.isNotBlank() && sessions.load() != null

    /** Whether the server's speech engine answers now. False on any failure, quickly. */
    suspend fun available(): Boolean = runCatching {
        val credentials = remoteCredentials(appContext, sessions)
        val raw = credentials.call { token -> remoteJsonRequest("GET", "/v1/speech/status", credentials.baseUrl, token, null, 1_500, 2_500) }
        JSONObject(raw).optBoolean("available")
    }.getOrDefault(false)

    /** The text of the whole recording so far. Throws when the server cannot transcribe it. */
    suspend fun transcribe(pcm: ByteArray, language: String?): String {
        val credentials = remoteCredentials(appContext, sessions)
        val query = language?.let { "?language=" + URLEncoder.encode(it, "UTF-8") }.orEmpty()
        val raw = credentials.call { token -> remoteAudioRequest("/v1/speech/transcribe$query", credentials.baseUrl, token, pcm) }
        return JSONObject(raw).optString("text").trim()
    }
}

private suspend fun remoteAudioRequest(path: String, baseUrl: String, token: String, pcm: ByteArray): String = withContext(Dispatchers.IO) {
    val connection = (URL(baseUrl + path).openConnection() as HttpURLConnection).apply {
        requestMethod = "POST"
        instanceFollowRedirects = false
        connectTimeout = 2_500
        readTimeout = 15_000
        doOutput = true
        setRequestProperty("Accept", "application/json")
        setRequestProperty("Authorization", "Bearer $token")
        setRequestProperty("Content-Type", "application/octet-stream")
        setFixedLengthStreamingMode(pcm.size)
        outputStream.use { it.write(pcm) }
    }
    try {
        val status = connection.responseCode
        val raw = (if (status in 200..299) connection.inputStream else connection.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (status !in 200..299) throw ApiException(status, runCatching { JSONObject(raw).optString("message") }.getOrNull().orEmpty().ifBlank { "Server speech failed ($status)" })
        raw
    } finally {
        connection.disconnect()
    }
}
