package com.venusta.server.speech

import io.ktor.http.HttpHeaders
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private val speechJson = Json { ignoreUnknownKeys = true }

/** The Whisper server on the internal inference network. */
internal class SpeechEngine(private val baseUrl: String) {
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
