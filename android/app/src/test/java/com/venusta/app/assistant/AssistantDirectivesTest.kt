package com.venusta.app.assistant

import com.venusta.app.ai.nativeTextDirective
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantDirectivesTest {
    @Test fun `a tool name in type is read as a tool call`() {
        val directive = AssistantDirectiveParser.parse("""{"type":"change_setting","arguments":{"setting":"mode","value":"dark"}}""")
        assertEquals("change_setting", (directive as AssistantModelDirective.ToolCall).name)
    }

    @Test fun `parser preserves an unknown tool so gateway can explain and repair it`() {
        val parsed = AssistantDirectiveParser.parse(
            "{\"type\":\"tool_call\",\"id\":\"call-1\",\"name\":\"period_summary\",\"arguments\":{}}"
        ) as AssistantModelDirective.ToolCall

        assertEquals("call-1", parsed.id)
        assertEquals("period_summary", parsed.name)
    }

    @Test fun `parser reads a directive wrapped in its own kind`() {
        val parsed = AssistantDirectiveParser.parse(
            "{\"tool_call\":{\"type\":\"find_activity\",\"id\":\"1\",\"name\":\"find_activity\",\"arguments\":{\"text\":\"lunch\"}}}"
        ) as AssistantModelDirective.ToolCall
        assertEquals("find_activity", parsed.name)
        assertEquals("lunch", parsed.arguments.getString("text"))

        val final = AssistantDirectiveParser.parse("{\"final\":{\"message\":\"Done\"}}") as AssistantModelDirective.Final
        assertEquals("Done", final.message)
    }

    @Test fun `parser still refuses an unknown wrapper`() {
        assertTrue(runCatching { AssistantDirectiveParser.parse("{\"answer\":{\"message\":\"hi\"}}") }.isFailure)
    }

    @Test fun `parser rejects multiple directives in one model turn`() {
        val value = "{\"type\":\"tool_call\",\"id\":\"1\",\"name\":\"find_activity\",\"arguments\":{}} " +
            "{\"type\":\"final\",\"message\":\"done\"}"

        assertTrue(runCatching { AssistantDirectiveParser.parse(value) }.isFailure)
    }

    @Test fun `assistant display messages allow newlines but reject hidden controls`() {
        assertEquals("First line\nSecond line", validateAssistantMessage("First line\nSecond line", 100))
        assertTrue(runCatching { validateAssistantMessage("bad\u0000value", 100) }.isFailure)
    }

    @Test fun `a directive written as text is read as the directive`() {
        val call = """{"type":"tool_call","id":"3","name":"find_activity","arguments":{"kind":"spending","period":"THIS_MONTH"}}"""
        assertTrue(AssistantDirectiveParser.parse(nativeTextDirective(call)) is AssistantModelDirective.ToolCall)
        assertEquals(AssistantModelDirective.Final("Hello"), AssistantDirectiveParser.parse(nativeTextDirective("""{"type":"final","message":"Hello"}""")))
        assertEquals(AssistantModelDirective.Final("{braces} are fine."), AssistantDirectiveParser.parse(nativeTextDirective("{braces} are fine.")))
    }
}
