package com.venusta.app.ui

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.Locale
import kotlinx.coroutines.launch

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

/**
 * Turns Android's loudness readings (dB, roughly -2 to 10) into a bar height from 0 to 1 that follows the
 * voice closely. It learns the room's background level and the loudest recent speech, spreads the voice
 * between the two, and curves the result so soft and loud speech look clearly different.
 */
internal class VoiceLevelMeter(
    /** A smaller spread is treated as noise, so a quiet room stays flat. */
    private val minRangeDb: Float = 6f,
    private val noiseMarginDb: Float = .8f,
    /** How fast, per reading, the floor creeps up and the peak falls back. */
    private val floorRise: Float = .01f,
    private val peakFall: Float = .015f
) {
    private var floor = Float.NaN
    private var peak = Float.NaN

    fun feed(rmsDb: Float): Float {
        if (floor.isNaN()) { floor = rmsDb; peak = rmsDb + minRangeDb }
        // The floor falls at once to a quieter reading and creeps up slowly; the peak does the opposite.
        floor = if (rmsDb < floor) rmsDb else floor + (rmsDb - floor) * floorRise
        peak = if (rmsDb > peak) rmsDb else peak - (peak - rmsDb) * peakFall
        val range = maxOf(peak - floor, minRangeDb)
        val share = ((rmsDb - floor - noiseMarginDb) / (range - noiseMarginDb)).coerceIn(0f, 1f)
        return Math.pow(share.toDouble(), CURVE).toFloat()
    }

    companion object {
        const val CURVE = 1.35

        /** Tuned for the microphone's own level, in dB below full scale, measured every 20 ms. */
        fun forMicrophone() = VoiceLevelMeter(minRangeDb = 18f, noiseMarginDb = 4f, floorRise = .002f, peakFall = .004f)
    }
}

/** The waveform shows the last 3 seconds: one sample every [WAVE_STEP_MS]. */
internal const val WAVE_STEP_MS = 100L
internal const val WAVE_SAMPLES = 30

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

// Constants from newer Android versions, so the app also compiles their meaning on older ones.
private const val ERROR_CLIENT = 5
/** Ours: the phone has no on-device recognizer. */
internal const val ERROR_NO_ON_DEVICE = -1
private const val ERROR_LANGUAGE_NOT_SUPPORTED = 12
private const val ERROR_LANGUAGE_UNAVAILABLE = 13

/**
 * Records the microphone at 16 kHz and measures its loudness every 20 ms, so the waveform follows the voice
 * closely. The audio goes to Android's on-device recognizer through a pipe, or to [onAudio] for the server
 * engine; nothing is stored on the phone.
 */
@android.annotation.SuppressLint("MissingPermission")
internal class MicCapture(private val onAudio: ((ByteArray) -> Unit)? = null, private val onLevelDb: (Float) -> Unit) {
    @Volatile private var running = false
    @Volatile private var sink: java.io.OutputStream? = null
    private var reader: Thread? = null
    private var writer: Thread? = null
    private val chunks = java.util.concurrent.ArrayBlockingQueue<ByteArray>(64)

    /** Starts recording. Returns false if the microphone cannot be opened. */
    fun start(): Boolean {
        if (running) return true
        val minimum = android.media.AudioRecord.getMinBufferSize(RATE, android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT)
        if (minimum <= 0) return false
        val record = runCatching {
            android.media.AudioRecord(
                android.media.MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE,
                android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum, RATE)
            )
        }.getOrNull() ?: return false
        if (record.state != android.media.AudioRecord.STATE_INITIALIZED) { record.release(); return false }
        running = true
        chunks.clear()
        reader = Thread({ read(record) }, "venusta-voice-read").apply { start() }
        // A separate writer, so a recognizer that reads slowly never stalls the level meter.
        writer = Thread({ write() }, "venusta-voice-write").apply { start() }
        return true
    }

    /** A new stream of the live audio for one recognizer session; the previous one ends. */
    fun newStream(): android.os.ParcelFileDescriptor {
        val (read, write) = android.os.ParcelFileDescriptor.createPipe()
        endStream()
        chunks.clear()
        sink = android.os.ParcelFileDescriptor.AutoCloseOutputStream(write)
        return read
    }

    /** Ends the current stream; the recognizer then finishes with what it heard. */
    fun endStream() {
        val old = sink
        sink = null
        runCatching { old?.close() }
    }

    fun stop() {
        running = false
        endStream()
        reader?.interrupt(); writer?.interrupt()
        reader = null; writer = null
    }

    private fun read(record: android.media.AudioRecord) {
        val samples = ShortArray(RATE / 50)
        try {
            record.startRecording()
            while (running) {
                val count = record.read(samples, 0, samples.size)
                if (count <= 0) continue
                var sum = 0.0
                val bytes = ByteArray(count * 2)
                for (index in 0 until count) {
                    val sample = samples[index].toInt()
                    sum += sample.toDouble() * sample
                    bytes[2 * index] = (sample and 0xff).toByte()
                    bytes[2 * index + 1] = (sample shr 8).toByte()
                }
                val rms = kotlin.math.sqrt(sum / count)
                onLevelDb((20 * kotlin.math.log10(maxOf(rms, 1.0) / 32_768.0)).toFloat())
                onAudio?.invoke(bytes)
                if (sink != null) chunks.offer(bytes)
            }
        } catch (_: Throwable) {
        } finally {
            runCatching { record.stop() }
            record.release()
        }
    }

    private fun write() {
        try {
            while (running) {
                val bytes = chunks.poll(200, java.util.concurrent.TimeUnit.MILLISECONDS) ?: continue
                val out = sink ?: continue
                try { out.write(bytes) } catch (_: java.io.IOException) { if (sink === out) sink = null }
            }
        } catch (_: InterruptedException) {
        }
    }

    companion object {
        const val RATE = 16_000
    }
}

/** A speech engine for the message bar. Create, use and destroy it on the main thread. */
internal interface VoiceEngine {
    interface Events {
        fun onReady()
        /** The voice level, 0 to 1, from [VoiceLevelMeter]. */
        fun onLevel(level: Float)
        fun onHeard(text: String)
        /** Returns true to keep listening for the next piece of speech. [last] means the engine has stopped. */
        fun onFinished(text: String?, last: Boolean): Boolean
        /** Returns true to keep listening, after a pause with no words. */
        fun onError(code: Int): Boolean
    }

    fun start()
    /** Stops listening; the engine still returns what it heard. */
    fun stop()
    fun cancel()
    fun destroy()
}

/** Android's on-device recognizer. */
internal class OnDeviceSpeech(private val context: Context, private val events: VoiceEngine.Events) : VoiceEngine {
    private var recognizer: SpeechRecognizer? = null
    private var lastLevelAt = 0L
    private val meter = VoiceLevelMeter()
    /** The loudest reading since the last one sent, so short syllables are not lost. */
    private var loudest = 0f
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val micMeter = VoiceLevelMeter.forMicrophone()
    @Volatile private var micLoudest = 0f
    @Volatile private var micChunks = 0
    /**
     * From Android 13 the app records the microphone itself and gives the audio to the recognizer, which
     * reports loudness only about every 0.6 s. Null when the recognizer opens the microphone.
     */
    private var capture: MicCapture? = null
    private var handedStream: android.os.ParcelFileDescriptor? = null

    override fun start() {
        if (Build.VERSION.SDK_INT < 31 || !SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
            events.onError(ERROR_NO_ON_DEVICE)
            return
        }
        val active = recognizer ?: SpeechRecognizer.createOnDeviceSpeechRecognizer(context).also { created ->
            created.setRecognitionListener(listener)
            recognizer = created
        }
        val own = ownMicrophone()
        if (own == null) { active.startListening(intent()); return }
        val stream = own.newStream()
        active.startListening(intent().apply {
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, stream)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, android.media.AudioFormat.ENCODING_PCM_16BIT)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, MicCapture.RATE)
        })
        // startListening sends the request later, so keep the read end open until the recognizer is ready.
        closeHandedStream()
        handedStream = stream
    }

    private fun closeHandedStream() {
        runCatching { handedStream?.close() }
        handedStream = null
    }

    override fun stop() {
        capture?.endStream()
        recognizer?.stopListening()
    }

    override fun cancel() {
        endCapture()
        recognizer?.cancel()
    }

    override fun destroy() {
        endCapture()
        recognizer?.destroy()
        recognizer = null
    }

    private fun ownMicrophone(): MicCapture? {
        if (Build.VERSION.SDK_INT < 33) return null
        capture?.let { return it }
        val created = MicCapture(onAudio = null) { db ->
            // On the recording thread: keep the loudest 20 ms reading, and hand one to the screen every 40 ms.
            micLoudest = maxOf(micLoudest, micMeter.feed(db))
            if (++micChunks % 2 == 0) {
                val level = micLoudest
                micLoudest = 0f
                main.post { if (capture != null) events.onLevel(level) }
            }
        }
        if (!created.start()) return null
        capture = created
        return created
    }

    private fun endCapture() {
        closeHandedStream()
        capture?.stop()
        capture = null
    }

    private fun intent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, SILENCE_MS)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, SILENCE_MS)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            // The recognizer now holds its own copy of the audio stream.
            closeHandedStream()
            events.onReady()
        }
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) {
            if (capture != null) return
            val now = android.os.SystemClock.uptimeMillis()
            loudest = maxOf(loudest, meter.feed(rmsdB))
            if (now - lastLevelAt >= LEVEL_INTERVAL_MS) { lastLevelAt = now; events.onLevel(loudest); loudest = 0f }
        }
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onPartialResults(partialResults: Bundle?) = events.onHeard(best(partialResults).orEmpty())
        override fun onResults(results: Bundle?) { if (events.onFinished(best(results), last = false)) start() else endCapture() }
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
        override fun onError(error: Int) {
            if (error == ERROR_LANGUAGE_UNAVAILABLE && Build.VERSION.SDK_INT >= 33) {
                // Ask Android to fetch the language pack; the user tries again when it is there.
                runCatching { recognizer?.triggerModelDownload(intent()) }
            }
            if (events.onError(error)) start() else endCapture()
        }
    }

    private fun best(bundle: Bundle?): String? =
        bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }

    companion object {
        private const val SILENCE_MS = 8_000L
        private const val LEVEL_INTERVAL_MS = 30L

        fun available(context: Context): Boolean =
            Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
    }
}

/** Ours: the server's speech engine did not answer, and no words came back. */
internal const val ERROR_SERVER_SPEECH = -2

/**
 * Speech to text on the user's own server. The app records the microphone and, about every 1.5 seconds
 * while the user speaks, sends the whole recording so far; the server's Whisper model returns the text of
 * all of it, so earlier words can still be corrected and none are lost. Listening ends after
 * [KEEP_LISTENING_MS] without voice, at [MAX_SERVER_SPEECH_BYTES], or when the user stops.
 */
internal class ServerSpeech(
    private val client: com.venusta.app.ServerSpeechClient,
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val events: VoiceEngine.Events,
    private val language: String? = Locale.getDefault().language.takeIf { it.length in 2..3 }
) : VoiceEngine {
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private val meter = VoiceLevelMeter.forMicrophone()
    private val audio = java.io.ByteArrayOutputStream()
    private var capture: MicCapture? = null
    private var loop: kotlinx.coroutines.Job? = null
    @Volatile private var loudest = 0f
    @Volatile private var chunks = 0
    @Volatile private var lastVoiceAt = 0L
    @Volatile private var spoke = false
    private var sentBytes = 0
    private var text = ""
    private var failed = false
    private var finishing = false

    override fun start() {
        synchronized(audio) { audio.reset() }
        sentBytes = 0; text = ""; failed = false; finishing = false; spoke = false
        lastVoiceAt = android.os.SystemClock.uptimeMillis()
        val mic = MicCapture(onAudio = { bytes -> synchronized(audio) { if (audio.size() < MAX_SERVER_SPEECH_BYTES) audio.write(bytes) } }) { db ->
            val level = meter.feed(db)
            if (level >= VOICE_LEVEL) { lastVoiceAt = android.os.SystemClock.uptimeMillis(); spoke = true }
            loudest = maxOf(loudest, level)
            if (++chunks % 2 == 0) {
                val shown = loudest
                loudest = 0f
                main.post { if (capture != null) events.onLevel(shown) }
            }
        }
        if (!mic.start()) { events.onError(SpeechRecognizer.ERROR_AUDIO); return }
        capture = mic
        events.onReady()
        loop = scope.launch {
            while (true) {
                kotlinx.coroutines.delay(SEND_EVERY_MS)
                val quiet = android.os.SystemClock.uptimeMillis() - lastVoiceAt >= KEEP_LISTENING_MS
                if (quiet || recorded() >= MAX_SERVER_SPEECH_BYTES) break
                if (spoke && !failed && recorded() - sentBytes >= MIN_NEW_BYTES) send()
            }
            finish()
        }
    }

    private fun recorded(): Int = synchronized(audio) { audio.size() }

    private suspend fun send() {
        val pcm = synchronized(audio) { audio.toByteArray() }
        if (pcm.size < MIN_SERVER_SPEECH_BYTES) return
        try {
            val words = client.transcribe(pcm, language)
            sentBytes = pcm.size
            if (words.isNotBlank() && words != text) { text = words; events.onHeard(words) }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }

    private suspend fun finish() {
        if (finishing) return
        finishing = true
        capture?.stop()
        capture = null
        if (spoke && !failed && recorded() > sentBytes) send()
        synchronized(audio) { audio.reset() }
        if (failed && text.isBlank()) events.onError(ERROR_SERVER_SPEECH) else events.onFinished(text.ifBlank { null }, last = true)
    }

    override fun stop() {
        if (finishing) return
        val running = loop ?: return
        loop = null
        scope.launch {
            // Finish here rather than in the loop, so a stop is not delayed by the loop's wait.
            running.cancel()
            running.join()
            finish()
        }
    }

    override fun cancel() {
        finishing = true
        loop?.cancel()
        loop = null
        capture?.stop()
        capture = null
        synchronized(audio) { audio.reset() }
    }

    override fun destroy() = cancel()

    companion object {
        private const val SEND_EVERY_MS = 1_500L
        /** The meter's output, 0 to 1, that counts as speaking rather than room noise. */
        private const val VOICE_LEVEL = .18f
        /** Half a second of new audio before the next request. */
        private const val MIN_NEW_BYTES = MicCapture.RATE
        /** Half a second: anything shorter is a tap, not speech. */
        private const val MIN_SERVER_SPEECH_BYTES = MicCapture.RATE
    }
}

/** The server accepts up to 120 seconds; the app stops a little before. */
internal const val MAX_SERVER_SPEECH_BYTES = 115 * MicCapture.RATE * 2
