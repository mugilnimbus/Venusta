package com.venusta.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone assistant sizes its requests to the context Nimbus AI gives each chat, not to the app's own setting. */
class NimbusContextTest {
    @Test
    fun readsTheContextSizeFromNimbusStatus() {
        assertEquals(4_096, nimbusContextTokens("""{"available":true,"modelId":"gemma-4-e4b-it","contextTokens":4096,"contextWindow":32768}"""))
    }

    @Test
    fun anOlderNimbusWithoutTheFieldGivesZero() {
        assertEquals(0, nimbusContextTokens("""{"available":true}"""))
        assertEquals(0, nimbusContextTokens("not json"))
    }

    @Test
    fun aToolResultLeavesRoomInAFourThousandTokenWindow() {
        val prompt = FinanceAssistantTools.nativeSystemPrompt(AssistantToolSet.CORE)
        val tools = AssistantToolServer.responsesTools(AssistantToolServer.definitions(AssistantToolSet.CORE))
        val limit = assistantToolResultLimit(4_096, 384, prompt.length + tools.length)
        // Prompt, tools and one full tool result must fit in the window with the reply room to spare.
        assertTrue("limit $limit", (prompt.length + tools.length + limit) / 4 + 384 < 4_096)
    }
}
