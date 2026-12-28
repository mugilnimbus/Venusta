package com.venusta.server.speech

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SpeechAudioTest {
    @Test fun `the size is checked before the audio is read`() {
        assertEquals("LENGTH_REQUIRED", speechBodyProblem(null)?.code)
        assertEquals("PAYLOAD_TOO_LARGE", speechBodyProblem(MAX_SPEECH_BYTES + 2)?.code)
        assertEquals("SPEECH_TOO_SHORT", speechBodyProblem(1_000)?.code)
        assertEquals("BAD_AUDIO", speechBodyProblem(32_001)?.code)
        assertNull(speechBodyProblem(32_000))
        assertNull(speechBodyProblem(MAX_SPEECH_BYTES))
    }

    @Test fun `phrases that the model writes for silence are dropped`() {
        assertEquals("", cleanTranscript(" Thank you. "))
        assertEquals("", cleanTranscript("[BLANK_AUDIO]"))
        assertEquals("Paid 12 euros for lunch", cleanTranscript(" (music) Paid 12 euros  for lunch "))
        assertEquals("Thank you for the 20 euros", cleanTranscript("Thank you for the 20 euros"))
    }
}
