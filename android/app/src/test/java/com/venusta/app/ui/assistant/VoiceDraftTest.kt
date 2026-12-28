package com.venusta.app.ui.assistant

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

    @Test fun `late words after stopping are ignored`() {
        assertEquals("", VoiceDraft().heard("late words", 0).fieldText)
    }
}
