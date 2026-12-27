package com.venusta.app.assistant

import com.venusta.app.eval.EvalLedger
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FinanceAssistantToolsTest {
    private val tools = FinanceAssistantTools({ EvalLedger.state }, { EvalLedger.today })

    @Test fun `assistant offers add, change and read tools but nothing that saves without the user`() {
        assertEquals(
            setOf(
                "add_expense", "add_income", "add_transfer", "add_loan", "add_loan_payment", "add_investment",
                "add_shared_expense", "add_settlement", "add_schedule", "set_budget",
                "edit_entry", "delete_entry", "change_setting",
                "find_activity", "get_details", "show_chart"
            ),
            FinanceAssistantTools.TOOL_NAMES
        )
        // No tool reaches security: sign-in, server, sync, backups, app lock, or erasing data.
        assertFalse(FinanceAssistantTools.TOOL_NAMES.any { name -> listOf("write", "save", "sync", "backup", "erase", "password", "server", "lock").any { name.contains(it) } })
    }

    @Test fun `tool mismatch feedback names the mistake and exact correction`() {
        val value = assistantToolError(
            "find_activity", "INVALID_DATE", "start 'yesterday' is not an ISO date.", "Send start as YYYY-MM-DD."
        )

        assertEquals("ERROR", value.getString("status"))
        assertTrue(value.getBoolean("retryable"))
        assertEquals("INVALID_DATE", value.getJSONObject("error").getString("code"))
        assertTrue(value.toString().contains("yesterday"))
        assertTrue(value.toString().contains("YYYY-MM-DD"))
    }

    @Test fun `the tool server offers every tool once with an argument schema`() {
        val full = AssistantToolDefinitions.definitions(AssistantToolSet.FULL)
        assertEquals(FinanceAssistantTools.TOOL_NAMES.toSet(), full.map { it.name }.toSet())
        assertEquals(full.size, full.map { it.name }.toSet().size)
        full.forEach { tool ->
            val schema = JSONObject(tool.inputSchema)
            assertEquals(tool.name, "object", schema.getString("type"))
            assertFalse(tool.name, schema.getBoolean("additionalProperties"))
            val required = schema.getJSONArray("required")
            (0 until required.length()).forEach { assertTrue(tool.name, schema.getJSONObject("properties").has(required.getString(it))) }
        }
        val core = AssistantToolDefinitions.definitions(AssistantToolSet.CORE).map { it.name }
        assertEquals(FinanceAssistantTools.TOOL_NAMES - FinanceAssistantTools.SERVER_ONLY_TOOLS, core.toSet())
    }

    @Test fun `a server only tool called on the phone ends the turn with an answer`() {
        val result = JSONObject(tools.execute("delete_entry", JSONObject().put("ref", "personal:x"), AssistantToolSet.CORE).resultJson)
        assertEquals("NOT_ON_THIS_PHONE", result.getJSONObject("error").getString("code"))
        assertFalse(result.getBoolean("retryable"))
    }

    @Test fun `core tools still work on the phone`() {
        val result = JSONObject(tools.execute("add_expense", JSONObject().put("amount", 12).put("category", "Food").put("account", "Cash"), AssistantToolSet.CORE).resultJson)
        assertEquals("OK", result.getString("status"))
    }
}
