package com.venusta.app.ui.assistant

import android.speech.SpeechRecognizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceDraftTest {
    @Test fun `words appear live and the final text fills the field`() {
        var draft = VoiceDraft().start("", 0)
        assertTrue(draft.listening)
        draft = draft.heard("spent twelve", 500)
        assertEquals("Spent twelve", draft.fieldText)
        val (done, field) = draft.heard("spent 12.50 on lunch", 900).stop().finish("spent 12.50 on lunch with cash")
        assertFalse(done.listening)
        assertEquals("Spent 12.50 on lunch with cash", field)
    }

    @Test fun `speech is added after text that was already typed`() {
        val (_, field) = VoiceDraft().start("Lunch", 0).finish("with cash")
        assertEquals("Lunch with cash", field)
    }

    @Test fun `a short pause keeps listening and joins the pieces`() {
        val first = VoiceDraft().start("", 0).heard("spent 12 on lunch", 1_000)
        val next = first.pieceEnded("spent 12 on lunch", 2_000)
        assertNotNull(next)
        assertEquals("Spent 12 on lunch", next!!.fieldText)
        val (_, field) = next.heard("with cash", 4_000).stop().finish("with cash")
        assertEquals("Spent 12 on lunch with cash", field)
    }

    @Test fun `listening ends after eight quiet seconds or when the user stops`() {
        val draft = VoiceDraft().start("", 0)
        assertNotNull(draft.pieceEnded(null, KEEP_LISTENING_MS - 1))
        assertNull(draft.pieceEnded(null, KEEP_LISTENING_MS))
        assertNull(draft.heard("rent", 100).stop().pieceEnded("rent", 200))
    }

    @Test fun `cancel puts back the text from before listening even after several pieces`() {
        val draft = VoiceDraft().start("Lunch", 0).heard("with cash", 500).pieceEnded("with cash", 900)!!.heard("today", 1_200)
        val (done, field) = draft.cancel()
        assertFalse(done.listening)
        assertEquals("Lunch", field)
    }

    @Test fun `an error keeps the words already heard without a nothing heard message`() {
        val (done, field) = VoiceDraft().start("", 0).heard("salary came in", 300).fail(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        assertEquals("Salary came in", field)
        assertNull(done.message)
    }

    @Test fun `silence with no words at all says what to do`() {
        val (done, field) = VoiceDraft().start("", 0).fail(SpeechRecognizer.ERROR_NO_MATCH)
        assertEquals("", field)
        assertEquals("I didn't catch that. Tap the mic and speak again.", done.message)
    }

    @Test fun `an empty final result keeps the last words heard`() {
        val (_, field) = VoiceDraft().start("", 0).heard("rent 900", 100).finish(null)
        assertEquals("Rent 900", field)
    }

    @Test fun `our own stop shows no message and a missing recognizer explains itself`() {
        assertNull(voiceErrorMessage(5))
        assertEquals(NO_ON_DEVICE_SPEECH_MESSAGE, voiceErrorMessage(ERROR_NO_ON_DEVICE))
        assertEquals(MIC_PERMISSION_MESSAGE, voiceErrorMessage(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS))
    }

    @Test fun `the voice level stays between zero and one and only while listening`() {
        val draft = VoiceDraft().start("", 0)
        assertEquals(0f, draft.level(-1f).level)
        assertEquals(1f, draft.level(3f).level)
        assertEquals(0f, VoiceDraft().level(.5f).level)
    }

    @Test fun `late words after stopping are ignored`() {
        assertEquals("", VoiceDraft().heard("late words", 0).fieldText)
    }

    @Test fun `a restarted preview keeps the words already shown`() {
        var draft = VoiceDraft().start("", 0)
        draft = draft.heard("I paid twelve euros for lunch at the station", 500)
        // Android's preview starts again with only the newest words.
        draft = draft.heard("with my card", 900)
        assertEquals("I paid twelve euros for lunch at the station with my card", draft.fieldText)
    }

    @Test fun `a final result with the whole piece is not repeated`() {
        val draft = VoiceDraft().start("", 0)
            .heard("I paid twelve euros for lunch at the station", 500)
            .heard("with my card", 900)
        val (_, field) = draft.stop().finish("I paid 12 euros for lunch at the station with my card")
        assertEquals("I paid 12 euros for lunch at the station with my card", field)
    }

    @Test fun `a final result with only the newest words follows the kept ones`() {
        val draft = VoiceDraft().start("", 0)
            .heard("I paid twelve euros for lunch at the station", 500)
            .heard("with my", 900)
        val next = draft.pieceEnded("with my card", 1_000)!!
        assertEquals("I paid twelve euros for lunch at the station with my card", next.fieldText)
    }

    @Test fun `corrections and growth are not restarts`() {
        assertFalse(previewRestarted("spent twelve on", "spent 12 on lunch"))
        assertFalse(previewRestarted("paid for lunch today", "paid for lunch"))
        assertFalse(previewRestarted("hi", "with"))
        assertTrue(previewRestarted("I paid twelve euros for lunch", "with cash"))
    }

    @Test fun `server text replaces the whole preview`() {
        // The server's text covers the whole recording, so a shorter correction is never a restart.
        var draft = VoiceDraft().start("", 0)
        draft = draft.heard("pay twelve euros for the lunch today", 500, restarts = false)
        draft = draft.heard("Paid €12 for lunch", 900, restarts = false)
        assertEquals("Paid €12 for lunch", draft.fieldText)
    }
}
