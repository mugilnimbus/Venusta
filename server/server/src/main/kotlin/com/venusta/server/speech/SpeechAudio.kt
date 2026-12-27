package com.venusta.server.speech

import com.venusta.server.http.ApiError
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Speech arrives as 16 kHz, 16-bit, mono PCM: the format Whisper models are trained on. */
internal const val SPEECH_SAMPLE_RATE = 16_000

internal const val MAX_SPEECH_SECONDS = 120

internal const val MAX_SPEECH_BYTES = MAX_SPEECH_SECONDS * SPEECH_SAMPLE_RATE * 2L

/** Under a third of a second is a tap, not speech. */
internal const val MIN_SPEECH_BYTES = SPEECH_SAMPLE_RATE * 2L / 3L

private val SPEECH_LANGUAGE = Regex("^[a-z]{2,3}$")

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
