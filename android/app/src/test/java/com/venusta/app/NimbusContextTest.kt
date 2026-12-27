package com.venusta.app

import org.junit.Assert.assertTrue
import org.junit.Test

/** The phone assistant sizes its requests to the context Nimbus AI gives each chat, not to the app's own setting. */
class NimbusContextTest {
    @Test
    fun aToolResultLeavesRoomInAFourThousandTokenWindow() {
        val prompt = FinanceAssistantTools.nativeSystemPrompt(AssistantToolSet.CORE)
        val tools = AssistantToolServer.responsesTools(AssistantToolServer.definitions(AssistantToolSet.CORE))
        val limit = assistantToolResultLimit(4_096, 384, prompt.length + tools.length)
        // Prompt, tools and one full tool result must fit in the window with the reply room to spare.
        assertTrue("limit $limit", (prompt.length + tools.length + limit) / 4 + 384 < 4_096)
    }
}
