package com.venusta.app.ui

import android.speech.SpeechRecognizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceDraftTest {
    @Test
    fun wordsAppearLiveAndTheFinalTextFillsTheField() {
        var draft = VoiceDraft().start("", 0)
        assertTrue(draft.listening)
        draft = draft.heard("spent twelve", 500)
        assertEquals("Spent twelve", draft.fieldText)
        val (done, field) = draft.heard("spent 12.50 on lunch", 900).stop().finish("spent 12.50 on lunch with cash")
        assertFalse(done.listening)
        assertEquals("Spent 12.50 on lunch with cash", field)
    }

    @Test
    fun speechIsAddedAfterTextThatWasAlreadyTyped() {
        val (_, field) = VoiceDraft().start("Lunch", 0).finish("with cash")
        assertEquals("Lunch with cash", field)
    }

    @Test
    fun aShortPauseKeepsListeningAndJoinsThePieces() {
        val first = VoiceDraft().start("", 0).heard("spent 12 on lunch", 1_000)
        val next = first.pieceEnded("spent 12 on lunch", 2_000)
        assertNotNull(next)
        assertEquals("Spent 12 on lunch", next!!.fieldText)
        val (_, field) = next.heard("with cash", 4_000).stop().finish("with cash")
        assertEquals("Spent 12 on lunch with cash", field)
    }

    @Test
    fun listeningEndsAfterEightQuietSecondsOrWhenTheUserStops() {
        val draft = VoiceDraft().start("", 0)
        assertNotNull(draft.pieceEnded(null, KEEP_LISTENING_MS - 1))
        assertNull(draft.pieceEnded(null, KEEP_LISTENING_MS))
        assertNull(draft.heard("rent", 100).stop().pieceEnded("rent", 200))
    }

    @Test
    fun cancelPutsBackTheTextFromBeforeListeningEvenAfterSeveralPieces() {
        val draft = VoiceDraft().start("Lunch", 0).heard("with cash", 500).pieceEnded("with cash", 900)!!.heard("today", 1_200)
        val (done, field) = draft.cancel()
        assertFalse(done.listening)
        assertEquals("Lunch", field)
    }

    @Test
    fun anErrorKeepsTheWordsAlreadyHeardWithoutANothingHeardMessage() {
        val (done, field) = VoiceDraft().start("", 0).heard("salary came in", 300).fail(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        assertEquals("Salary came in", field)
        assertNull(done.message)
    }

    @Test
    fun silenceWithNoWordsAtAllSaysWhatToDo() {
        val (done, field) = VoiceDraft().start("", 0).fail(SpeechRecognizer.ERROR_NO_MATCH)
        assertEquals("", field)
        assertEquals("I didn't catch that. Tap the mic and speak again.", done.message)
    }

    @Test
    fun anEmptyFinalResultKeepsTheLastWordsHeard() {
        val (_, field) = VoiceDraft().start("", 0).heard("rent 900", 100).finish(null)
        assertEquals("Rent 900", field)
    }

    @Test
    fun ourOwnStopShowsNoMessageAndAMissingRecognizerExplainsItself() {
        assertNull(voiceErrorMessage(5))
        assertEquals(NO_ON_DEVICE_SPEECH_MESSAGE, voiceErrorMessage(ERROR_NO_ON_DEVICE))
        assertEquals(MIC_PERMISSION_MESSAGE, voiceErrorMessage(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS))
    }

    @Test
    fun theVoiceLevelStaysBetweenZeroAndOneAndOnlyWhileListening() {
        val draft = VoiceDraft().start("", 0)
        assertEquals(0f, draft.level(-1f).level)
        assertEquals(1f, draft.level(3f).level)
        assertEquals(0f, VoiceDraft().level(.5f).level)
    }

    @Test
    fun theMeterKeepsAQuietRoomFlatAndSpreadsSpeechOverTheFullHeight() {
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

    @Test
    fun theMicrophoneMeterIgnoresRoomNoiseAndFollowsSyllables() {
        val meter = VoiceLevelMeter.forMicrophone()
        // A room at about -55 dB below full scale, wobbling a little every 20 ms.
        repeat(100) { assertTrue(meter.feed(-55f + (it % 3)) < .05f) }
        val syllable = meter.feed(-18f)
        val softer = meter.feed(-32f)
        assertTrue("syllable $syllable", syllable > .9f)
        assertTrue("softer $softer", softer in .1f..syllable - .3f)
        assertTrue(meter.feed(-55f) < .05f)
    }

    @Test
    fun theWaveformCoversThreeSeconds() {
        assertEquals(3_000L, WAVE_SAMPLES * WAVE_STEP_MS)
    }

    @Test
    fun lateWordsAfterStoppingAreIgnored() {
        assertEquals("", VoiceDraft().heard("late words", 0).fieldText)
    }

    @Test
    fun aRestartedPreviewKeepsTheWordsAlreadyShown() {
        var draft = VoiceDraft().start("", 0)
        draft = draft.heard("I paid twelve euros for lunch at the station", 500)
        // Android's preview starts again with only the newest words.
        draft = draft.heard("with my card", 900)
        assertEquals("I paid twelve euros for lunch at the station with my card", draft.fieldText)
    }

    @Test
    fun aFinalResultWithTheWholePieceIsNotRepeated() {
        val draft = VoiceDraft().start("", 0)
            .heard("I paid twelve euros for lunch at the station", 500)
            .heard("with my card", 900)
        val (_, field) = draft.stop().finish("I paid 12 euros for lunch at the station with my card")
        assertEquals("I paid 12 euros for lunch at the station with my card", field)
    }

    @Test
    fun aFinalResultWithOnlyTheNewestWordsFollowsTheKeptOnes() {
        val draft = VoiceDraft().start("", 0)
            .heard("I paid twelve euros for lunch at the station", 500)
            .heard("with my", 900)
        val next = draft.pieceEnded("with my card", 1_000)!!
        assertEquals("I paid twelve euros for lunch at the station with my card", next.fieldText)
    }

    @Test
    fun correctionsAndGrowthAreNotRestarts() {
        assertFalse(previewRestarted("spent twelve on", "spent 12 on lunch"))
        assertFalse(previewRestarted("paid for lunch today", "paid for lunch"))
        assertFalse(previewRestarted("hi", "with"))
        assertTrue(previewRestarted("I paid twelve euros for lunch", "with cash"))
    }

    @Test
    fun serverTextReplacesTheWholePreview() {
        // The server's text covers the whole recording, so a shorter correction is never a restart.
        var draft = VoiceDraft().start("", 0)
        draft = draft.heard("pay twelve euros for the lunch today", 500, restarts = false)
        draft = draft.heard("Paid €12 for lunch", 900, restarts = false)
        assertEquals("Paid €12 for lunch", draft.fieldText)
    }
}
