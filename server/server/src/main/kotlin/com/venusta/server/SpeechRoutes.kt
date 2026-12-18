package com.venusta.server

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import java.util.UUID

/** Speech arrives as 16 kHz, 16-bit, mono PCM: the format Whisper models are trained on. */
internal const val SPEECH_SAMPLE_RATE = 16_000
internal const val MAX_SPEECH_SECONDS = 120
internal const val MAX_SPEECH_BYTES = MAX_SPEECH_SECONDS * SPEECH_SAMPLE_RATE * 2L
/** Under a third of a second is a tap, not speech. */
internal const val MIN_SPEECH_BYTES = SPEECH_SAMPLE_RATE * 2L / 3L
/** The phone sends the growing recording about every 1.5 seconds while you speak. */
internal val SPEECH_POLICY = RateLimitPolicy(120, 60)
private val SPEECH_LANGUAGE = Regex("^[a-z]{2,3}$")
private val speechJson = Json { ignoreUnknownKeys = true }

@Serializable internal data class SpeechStatus(val available: Boolean)
@Serializable internal data class SpeechText(val text: String)

/** The language hint the phone sends ("en", "de"), or null to let the model detect it. */
internal fun speechLanguage(raw: String?): String? = raw?.trim()?.lowercase()?.substringBefore('-')?.takeIf(SPEECH_LANGUAGE::matches)

/** Checks the size of a PCM body before it is read. Returns an error, or null when it may be read. */
internal fun speechBodyProblem(contentLength: Long?): ApiError? = when {
    contentLength == null -> ApiError("LENGTH_REQUIRED", "Send the audio with its length")
    contentLength > MAX_SPEECH_BYTES -> ApiError("PAYLOAD_TOO_LARGE", "Speech is limited to $MAX_SPEECH_SECONDS seconds")
    contentLength < MIN_SPEECH_BYTES -> ApiError("SPEECH_TOO_SHORT", "Speak for at least a moment")
    contentLength % 2L != 0L -> ApiError("BAD_AUDIO", "Audio must be 16-bit PCM")
    else -> null
}

/** A WAV file around raw PCM, so the speech engine needs no format guessing. */
internal fun pcmToWav(pcm: ByteArray, sampleRate: Int = SPEECH_SAMPLE_RATE): ByteArray {
    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
    header.put("RIFF".toByteArray()).putInt(36 + pcm.size).put("WAVE".toByteArray())
    header.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(1).putInt(sampleRate).putInt(sampleRate * 2).putShort(2).putShort(16)
    header.put("data".toByteArray()).putInt(pcm.size)
    return header.array() + pcm
}

/** Whisper writes a few stock phrases for silence or noise. They are never what the user said to a finance app. */
internal fun cleanTranscript(raw: String): String {
    val text = raw.replace(Regex("\\[[^]]*]|\\([^)]*\\)"), " ").replace(Regex("\\s+"), " ").trim()
    val bare = text.lowercase().trim(' ', '.', '!', '?')
    return if (bare in SILENCE_PHRASES) "" else text
}

private val SILENCE_PHRASES = setOf("", "thank you", "thanks for watching", "thank you for watching", "you", "bye", "subtitles by the amara.org community")

/** The Whisper server on the internal inference network. */
internal class SpeechUpstream(private val baseUrl: String) {
    private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build()

    fun available(): Boolean = runCatching {
        val response = client.send(HttpRequest.newBuilder(URI("$baseUrl/health")).timeout(Duration.ofSeconds(2)).GET().build(), HttpResponse.BodyHandlers.discarding())
        response.statusCode() == 200
    }.getOrDefault(false)

    /** Returns the text, or null when the engine cannot be reached or failed. */
    fun transcribe(pcm: ByteArray, language: String?): String? = runCatching {
        val boundary = "venusta-" + UUID.randomUUID()
        val body = ByteArrayOutputStream()
        fun field(name: String, value: String) {
            body.write("--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n".toByteArray())
        }
        field("response_format", "json")
        field("temperature", "0.0")
        field("temperature_inc", "0.0")
        field("language", language ?: "auto")
        body.write("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"speech.wav\"\r\nContent-Type: audio/wav\r\n\r\n".toByteArray())
        body.write(pcmToWav(pcm))
        body.write("\r\n--$boundary--\r\n".toByteArray())
        val request = HttpRequest.newBuilder(URI("$baseUrl/inference"))
            .timeout(Duration.ofSeconds(30))
            .header(HttpHeaders.ContentType, "multipart/form-data; boundary=$boundary")
            .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()))
            .build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() != 200) return null
        cleanTranscript(speechJson.parseToJsonElement(response.body()).jsonObject["text"]?.jsonPrimitive?.contentOrNull.orEmpty())
    }.getOrNull()
}

/**
 * Speech to text for the assistant's microphone. Audio goes from the phone to this server only, is held in
 * memory for the one request, and is never stored or logged; neither is the text.
 */
internal fun Route.speechRoutes(database: Database, limiter: AbuseLimiter, upstream: SpeechUpstream) {
    suspend fun ApplicationCall.speechUser(key: String): AuthUser? {
        val auth = authenticate(database) ?: return null
        noStoreHeader()
        if (auth.guest) {
            respond(HttpStatusCode.Forbidden, ApiError("GROUP_GUEST", "Server speech is not available to group guests"))
            return null
        }
        if (!enforceRateLimit(limiter, key, auth.sessionId.toString(), SPEECH_POLICY)) return null
        return auth
    }

    get("/v1/speech/status") {
        call.speechUser("speech-status") ?: return@get
        call.respond(SpeechStatus(withContext(Dispatchers.IO) { upstream.available() }))
    }

    post("/v1/speech/transcribe") {
        call.speechUser("speech-transcribe") ?: return@post
        val length = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
        speechBodyProblem(length)?.let { problem ->
            val status = if (problem.code == "PAYLOAD_TOO_LARGE") HttpStatusCode.PayloadTooLarge else HttpStatusCode.BadRequest
            return@post call.respond(status, problem)
        }
        val pcm = call.receive<ByteArray>()
        if (pcm.size.toLong() != length) return@post call.respond(HttpStatusCode.BadRequest, ApiError("BAD_AUDIO", "The audio was cut off"))
        val text = withContext(Dispatchers.IO) { upstream.transcribe(pcm, speechLanguage(call.request.queryParameters["language"])) }
            ?: return@post call.respond(HttpStatusCode.ServiceUnavailable, ApiError("SPEECH_UNAVAILABLE", "Server speech is not running"))
        call.respond(SpeechText(text))
    }
}
