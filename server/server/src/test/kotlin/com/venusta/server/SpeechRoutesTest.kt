package com.venusta.server

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SpeechRoutesTest {
    @Test
    fun speechBodiesHaveTheirOwnSizeLimit() {
        assertEquals(MAX_SPEECH_BYTES, requestBodyLimit("/v1/speech/transcribe?language=en"))
        assertEquals(120L * 16_000L * 2L, MAX_SPEECH_BYTES)
    }

    @Test
    fun audioSizeIsCheckedBeforeReading() {
        assertEquals("LENGTH_REQUIRED", speechBodyProblem(null)?.code)
        assertEquals("PAYLOAD_TOO_LARGE", speechBodyProblem(MAX_SPEECH_BYTES + 2)?.code)
        assertEquals("SPEECH_TOO_SHORT", speechBodyProblem(1_000)?.code)
        assertEquals("BAD_AUDIO", speechBodyProblem(32_001)?.code)
        assertNull(speechBodyProblem(32_000))
        assertNull(speechBodyProblem(MAX_SPEECH_BYTES))
    }

    @Test
    fun languageHintIsAShortCodeOrNothing() {
        assertEquals("en", speechLanguage("en-GB"))
        assertEquals("de", speechLanguage(" DE "))
        assertNull(speechLanguage("auto; rm -rf"))
        assertNull(speechLanguage(null))
    }

    @Test
    fun wavHeaderDescribes16kMonoPcm() {
        val wav = pcmToWav(ByteArray(3_200))
        val header = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", String(wav, 0, 4))
        assertEquals("WAVE", String(wav, 8, 4))
        assertEquals(1, header.getShort(22).toInt())
        assertEquals(16_000, header.getInt(24))
        assertEquals(16, header.getShort(34).toInt())
        assertEquals(3_200, header.getInt(40))
        assertEquals(44 + 3_200, wav.size)
    }

    @Test
    fun stockSilencePhrasesAndSoundTagsAreDropped() {
        assertEquals("", cleanTranscript(" Thank you. "))
        assertEquals("", cleanTranscript("[BLANK_AUDIO]"))
        assertEquals("Paid 12 euros for lunch", cleanTranscript(" (music) Paid 12 euros  for lunch "))
        assertEquals("Thank you for the 20 euros", cleanTranscript("Thank you for the 20 euros"))
    }
}
