package com.venusta.app.assistant

import com.venusta.app.data.Budget
import com.venusta.app.eval.EvalLedger
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantSettingToolTest {
    // Savings listed first, as on a real phone where accounts were added in another order.
    private val ledger = EvalLedger.state.copy(
        budgets = listOf(Budget("Food", 30_000)),
        financialAccounts = EvalLedger.state.financialAccounts.sortedByDescending { it.name == "Savings" }
    )
    private val tools = FinanceAssistantTools({ ledger }, { EvalLedger.today })
    private fun run(name: String, args: String) = tools.execute(name, JSONObject(args))
    private fun error(name: String, args: String): String {
        val result = run(name, args)
        assertNull(result.draft)
        return JSONObject(result.resultJson).let { "${it.getString("status")} ${it.optJSONObject("error")?.optString("code") ?: it.optString("code")}" }
    }

    @Test fun `a setting names its old and new value`() {
        val setting = run("change_setting", """{"setting":"theme","value":"Dark"}""").draft!!.setting!!
        assertEquals("mode", setting.key)
        assertEquals("dark", setting.after)
        assertEquals("system", setting.before)
    }

    @Test fun `a home panel named in the value still works`() {
        val setting = run("change_setting", """{"setting":"home panel","value":"loans|off"}""").draft!!.setting!!
        assertEquals("loans" to "off", setting.key to setting.after)
    }

    @Test fun `security settings are out of reach`() {
        listOf("server", "password", "sync", "app_lock", "backup").forEach { key ->
            assertTrue(key, error("change_setting", """{"setting":"$key","value":"off"}""").contains("NOT_ALLOWED"))
        }
    }

    @Test fun `setting values are normalized or refused`() {
        assertEquals("off", AssistantSettings.normalize("loans", "Hide").getOrThrow())
        assertEquals("USD", AssistantSettings.normalize("currency", "usd").getOrThrow())
        assertTrue(AssistantSettings.normalize("month_start", "31").isFailure)
    }
}
