package com.venusta.app.ui.assistant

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
