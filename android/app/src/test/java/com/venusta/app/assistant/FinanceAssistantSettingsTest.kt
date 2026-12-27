package com.venusta.app.assistant

import com.venusta.app.ai.AiRuntimeSessionConfig
import com.venusta.app.eval.EvalLedger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FinanceAssistantSettingsTest {
    private val tools = FinanceAssistantTools({ EvalLedger.state }, { EvalLedger.today })

    @Test fun `a server session has a short prompt the tools and the overview as its first message`() {
        val settings = FinanceAssistantSettings()
        val config = assistantSessionConfig(AiRuntimeSessionConfig(clientName = "test", systemPrompt = "old", responseSchema = "{}"), settings, "Cash EUR 80.00")
        FinanceAssistantTools.TOOL_NAMES.forEach { assertFalse(it, config.systemPrompt.contains("$it(")) }
        assertFalse(config.systemPrompt.contains("JSON"))
        assertFalse(config.systemPrompt.contains("Cash EUR 80.00"))
        assertEquals("Ledger overview (background facts, not a request):\nCash EUR 80.00", config.contextMessage)
        assertEquals(null, config.responseSchema)
        val tools = org.json.JSONArray(config.tools!!)
        assertEquals(FinanceAssistantTools.TOOL_NAMES.size, tools.length())
        assertEquals("function", tools.getJSONObject(0).getString("type"))
        assertEquals("object", tools.getJSONObject(0).getJSONObject("parameters").getString("type"))
        assertTrue(config.tools!!.length < 32_000)
    }

    @Test fun `a phone session has the core tools and says where changes are made`() {
        val config = assistantSessionConfig(AiRuntimeSessionConfig(clientName = "test", systemPrompt = ""), FinanceAssistantSettings(), null, AssistantToolSet.CORE)
        val names = org.json.JSONArray(config.tools!!).let { tools -> (0 until tools.length()).map { tools.getJSONObject(it).getString("name") } }
        assertEquals(FinanceAssistantTools.TOOL_NAMES - FinanceAssistantTools.SERVER_ONLY_TOOLS, names.toSet())
        assertFalse(config.systemPrompt.contains("To change or remove a saved entry"))
        assertTrue(config.systemPrompt.contains("On this phone you add entries and look things up"))
        assertEquals(null, config.contextMessage)
    }
}
