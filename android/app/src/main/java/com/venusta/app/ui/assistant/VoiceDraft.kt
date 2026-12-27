package com.venusta.app.ui.assistant

import android.speech.SpeechRecognizer
import java.util.Locale

/**
 * Voice input for the assistant chat. Speech is recognised on this phone only, by Android's on-device
 * recognizer; no audio leaves the phone and none is stored. The words go into the message field, where
 * the user can edit them before sending.
 */
internal data class VoiceDraft(
    val listening: Boolean = false,
    /** The text that was in the field when listening started; ✕ puts it back. */
    val original: String = "",
    /** That text plus every finished piece of speech in this session. */
    val base: String = "",
    /** [base] when the current piece started; words kept from a restarted preview sit after it. */
    val pieceBase: String = "",
    /** Words of the piece being heard now. */
    val heard: String = "",
    /** When words last changed, or listening started, in milliseconds of uptime. */
    val quietSince: Long = 0,
    /** The user tapped stop or send: the next result ends the session. */
    val stopping: Boolean = false,
    /** The voice level now, 0 to 1, for the waveform and the glow. */
    val level: Float = 0f,
    val message: String? = null
) {
    /** What the message bar shows while listening. */
    val fieldText: String get() = joinSpeech(base, heard)

    fun start(current: String, now: Long) = VoiceDraft(listening = true, original = current, base = current, pieceBase = current, quietSince = now)

    /**
     * New words for the current piece. On a long piece Android's recognizer can restart its preview with only
     * the newest words; then the words shown so far are kept, so nothing disappears. [restarts] is false for
     * the server engine, whose text always covers the whole recording.
     */
    fun heard(text: String, now: Long, restarts: Boolean = true): VoiceDraft {
        val words = text.trim()
        if (!listening || words.isBlank() || words == heard) return this
        if (restarts && previewRestarted(heard, words)) return copy(base = joinSpeech(base, heard), heard = words, quietSince = now)
        return copy(heard = words, quietSince = now)
    }

    /** [value] is the meter's output, 0 to 1. */
    fun level(value: Float) = if (!listening) this else copy(level = value.coerceIn(0f, 1f))

    fun stop() = copy(stopping = true)

    /**
     * Android's recognizer ends a piece of speech on its own after a short pause. Unless the user
     * stopped, or nothing new was heard for [KEEP_LISTENING_MS], keep the words and listen again.
     * Returns the state to listen on with, or null when the session should end.
     */
    fun pieceEnded(text: String?, now: Long): VoiceDraft? {
        if (!listening || stopping) return null
        val words = text?.trim().orEmpty().ifBlank { heard }
        if (words.isBlank() && now - quietSince >= KEEP_LISTENING_MS) return null
        val joined = pieceText(words)
        return copy(base = joined, pieceBase = joined, heard = "", quietSince = if (words.isNotBlank()) now else quietSince)
    }

    /**
     * The field once a piece ends with [words]. If the preview restarted, the final words may repeat the kept
     * words or only follow them; either way each word appears once.
     */
    private fun pieceText(words: String): String {
        if (base == pieceBase) return joinSpeech(base, words)
        // The final text may write a number differently ("twelve", "12"), so its first two words decide.
        val kept = sameWords(base.removePrefix(pieceBase)).split(' ').take(2)
        val final = sameWords(words).split(' ').take(2)
        return if (final == kept) joinSpeech(pieceBase, words) else joinSpeech(base, words)
    }

    /** The session ended. Returns the new state and the text for the field. */
    fun finish(text: String?): Pair<VoiceDraft, String> {
        val words = text?.trim().orEmpty().ifBlank { heard }
        return VoiceDraft() to pieceText(words)
    }

    /** ✕: the field goes back to what it held before listening. */
    fun cancel(): Pair<VoiceDraft, String> = VoiceDraft() to original

    /**
     * A recognizer error. Words already heard stay in the field. "Nothing heard" is only worth a
     * message when no words came in the whole session.
     */
    fun fail(code: Int): Pair<VoiceDraft, String> {
        val text = joinSpeech(base, heard)
        val silent = code == SpeechRecognizer.ERROR_NO_MATCH || code == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
        val message = if (silent && text != original) null else voiceErrorMessage(code)
        return VoiceDraft(message = message) to text
    }
}

/** Words without case or punctuation, to compare two versions of the same speech. */
private fun sameWords(text: String): String = text.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

/**
 * True when a new preview is not the old one grown or corrected, but a fresh start with only the newest
 * words: it is clearly shorter and does not begin like the old one.
 */
internal fun previewRestarted(old: String, new: String): Boolean {
    val before = sameWords(old).split(' ').filter(String::isNotBlank)
    val after = sameWords(new).split(' ').filter(String::isNotBlank)
    if (before.size < 3 || after.size * 2 > before.size + 1) return false
    return after.first() != before.first() && !sameWords(old).startsWith(sameWords(new))
}

/** Listening ends after this long with no new words. */
internal const val KEEP_LISTENING_MS = 8_000L

internal fun joinSpeech(base: String, words: String): String = when {
    words.isBlank() -> base
    base.isBlank() -> words.replaceFirstChar { it.titlecase(Locale.getDefault()) }
    base.endsWith(" ") || base.endsWith("\n") -> base + words
    else -> "$base $words"
}.take(2_000)

internal fun voiceErrorMessage(code: Int): String? = when (code) {
    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "I didn't catch that. Tap the mic and speak again."
    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> MIC_PERMISSION_MESSAGE
    SpeechRecognizer.ERROR_AUDIO -> "The microphone is in use by another app. Close it and try again."
    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Voice input is busy. Try again in a moment."
    ERROR_LANGUAGE_NOT_SUPPORTED -> "This phone cannot recognise ${Locale.getDefault().displayLanguage} speech on the device."
    ERROR_LANGUAGE_UNAVAILABLE -> "Android is downloading the ${Locale.getDefault().displayLanguage} speech pack. Try again in a minute."
    ERROR_NO_ON_DEVICE -> NO_ON_DEVICE_SPEECH_MESSAGE
    ERROR_SERVER_SPEECH -> "Your server's speech didn't answer. Tap the mic again to use this phone's speech."
    ERROR_CLIENT -> null // Our own stop or cancel.
    else -> "Voice input stopped. Tap the mic to try again."
}

internal const val MIC_PERMISSION_MESSAGE =
    "Voice input needs the microphone. Allow it in Settings → Apps → Venusta → Permissions."

internal const val NO_ON_DEVICE_SPEECH_MESSAGE =
    "Voice input needs Android's on-device speech recognition, and this phone does not have it."
