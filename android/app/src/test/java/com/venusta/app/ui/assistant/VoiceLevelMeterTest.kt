package com.venusta.app.ui.assistant

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceLevelMeterTest {
    @Test fun `the meter keeps a quiet room flat and spreads speech over the full height`() {
        val meter = VoiceLevelMeter()
        // Background hum around 0 dB.
        repeat(40) { assertTrue(meter.feed(if (it % 2 == 0) 0f else .4f) < .1f) }
        // Speech: soft and loud syllables give clearly different bars, and the loudest reaches the top.
        val loud = meter.feed(9f)
        val soft = meter.feed(3f)
        val louder = meter.feed(9f)
        assertEquals(1f, loud, .001f)
        assertTrue("soft $soft should be well under loud", soft < .5f)
        assertTrue(louder > .9f)
        // Back to the hum: the bar falls flat again.
        assertTrue(meter.feed(0f) < .05f)
    }

    @Test fun `the microphone meter ignores room noise and follows syllables`() {
        val meter = VoiceLevelMeter.forMicrophone()
        // A room at about -55 dB below full scale, wobbling a little every 20 ms.
        repeat(100) { assertTrue(meter.feed(-55f + (it % 3)) < .05f) }
        val syllable = meter.feed(-18f)
        val softer = meter.feed(-32f)
        assertTrue("syllable $syllable", syllable > .9f)
        assertTrue("softer $softer", softer in .1f..syllable - .3f)
        assertTrue(meter.feed(-55f) < .05f)
    }

    @Test fun `the waveform covers three seconds`() {
        assertEquals(3_000L, WAVE_SAMPLES * WAVE_STEP_MS)
    }
}
