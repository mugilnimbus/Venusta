package com.venusta.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Issues #19 and #20: the turn trace and the correction rate. */
class AssistantTracesTest {
    private val turn = AssistantTurnTrace(
        id = "t1", startedAtMillis = 1_000, promptVersion = 5, modelId = "gemma", backend = "On this phone",
        contextTokens = 8_192, maxOutputTokens = 1_024, maxToolCalls = 6,
        tools = listOf(AssistantToolTrace("add_expense", "{\"amount\":12}", 240, "OK")),
        inputTokens = 900, outputTokens = 100, outcome = "entries", cards = 1
    )

    @Test fun `a trace survives encoding`() {
        val saved = AssistantTraces.saved(listOf(turn), "t1", "record-1", "message-1", 5_000)
        assertEquals(saved, AssistantTraces.decode(AssistantTraces.encode(saved)))
    }

    @Test fun `an undo counts against the turn that saved it`() {
        val traces = AssistantTraces.undone(AssistantTraces.saved(listOf(turn), "t1", "record-1", "message-1", 5_000), "message-1")
        assertEquals(1, traces.single().undone)
        assertEquals(1.0, AssistantTraces.summary(traces).correctionRate!!, 0.0)
    }

    @Test fun `an edit soon after the save is a correction, once`() {
        val saved = AssistantTraces.saved(listOf(turn), "t1", "record-1", "message-1", 5_000)
        val once = AssistantTraces.edited(saved, "record-1", 5_000 + 60_000)
        val twice = AssistantTraces.edited(once, "record-1", 5_000 + 120_000)
        assertEquals(1, twice.single().corrected)
    }

    @Test fun `an edit long after the save is not a correction`() {
        val saved = AssistantTraces.saved(listOf(turn), "t1", "record-1", "message-1", 5_000)
        val late = AssistantTraces.edited(saved, "record-1", 5_000 + AssistantTraces.CORRECTION_WINDOW_MILLIS + 1)
        assertEquals(0, late.single().corrected)
    }

    @Test fun `no saves means no correction rate`() {
        assertNull(AssistantTraces.summary(listOf(turn)).correctionRate)
        assertEquals(1_000, AssistantTraces.summary(listOf(turn)).tokensPerTurn)
    }

    @Test fun `the fullest context survives a round trip and shows as a share of the limit`() {
        val full = turn.copy(id = "t2", peakContextTokens = 3_000, contextLimit = 4_000)
        val decoded = AssistantTraces.decode(AssistantTraces.encode(listOf(turn, full)))
        assertEquals(3_000, decoded.last().peakContextTokens)
        assertEquals(0.75, AssistantTraces.summary(decoded).fullestContext!!, 0.0)
        assertNull(AssistantTraces.summary(listOf(turn)).fullestContext)
    }

    @Test fun `only the newest turns are kept`() {
        val many = (1..AssistantTraces.KEPT_TURNS + 5).fold(emptyList<AssistantTurnTrace>()) { list, n ->
            AssistantTraces.upsert(list, turn.copy(id = "t$n", startedAtMillis = n.toLong()))
        }
        assertEquals(AssistantTraces.KEPT_TURNS, many.size)
        assertEquals("t6", many.first().id)
    }
}
