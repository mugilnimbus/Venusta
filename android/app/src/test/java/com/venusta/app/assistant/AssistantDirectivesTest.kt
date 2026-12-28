package com.venusta.app.assistant

import com.venusta.app.ai.nativeTextDirective
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantDirectivesTest {
    @Test fun `parser preserves an unknown tool so gateway can explain and repair it`() {
        val parsed = AssistantDirectiveParser.parse(
            "{\"type\":\"tool_call\",\"id\":\"call-1\",\"name\":\"period_summary\",\"arguments\":{}}"
        ) as AssistantModelDirective.ToolCall

        assertEquals("call-1", parsed.id)
        assertEquals("period_summary", parsed.name)
    }

    @Test fun `parser rejects multiple directives in one model turn`() {
        val value = "{\"type\":\"tool_call\",\"id\":\"1\",\"name\":\"find_activity\",\"arguments\":{}} " +
            "{\"type\":\"final\",\"message\":\"done\"}"

        assertTrue(runCatching { AssistantDirectiveParser.parse(value) }.isFailure)
    }

    @Test fun `a directive written as text is read as the directive`() {
        val call = """{"type":"tool_call","id":"3","name":"find_activity","arguments":{"kind":"spending","period":"THIS_MONTH"}}"""
        assertTrue(AssistantDirectiveParser.parse(nativeTextDirective(call)) is AssistantModelDirective.ToolCall)
        assertEquals(AssistantModelDirective.Final("Hello"), AssistantDirectiveParser.parse(nativeTextDirective("""{"type":"final","message":"Hello"}""")))
        assertEquals(AssistantModelDirective.Final("{braces} are fine."), AssistantDirectiveParser.parse(nativeTextDirective("{braces} are fine.")))
    }
}
