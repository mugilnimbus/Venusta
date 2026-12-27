package com.venusta.app.assistant

import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.DEFAULT_CASH_ACCOUNT_ID
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.FriendGroup
import com.venusta.app.data.SharedExpense
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionType
import java.time.LocalDate
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantToolResultsTest {
    private val today = LocalDate.now()
    private val bank = DEFAULT_BANK_ACCOUNT_ID
    private fun ledger(groupName: String = "Goa trip"): FinanceState {
        val accounts = listOf(
            FinancialAccount(bank, "Bank", FinancialAccountType.BANK, openingBalanceMinor = 5_000_000),
            FinancialAccount(DEFAULT_CASH_ACCOUNT_ID, "Cash", FinancialAccountType.CASH),
            FinancialAccount("card", "Visa Card", FinancialAccountType.CREDIT_CARD),
            FinancialAccount("upi", "Wallet", FinancialAccountType.DIGITAL_WALLET)
        )
        val transactions = (0 until 60).map { i ->
            Transaction(
                "t$i", 10_000L + i * 137, if (i % 7 == 0) TransactionType.INCOME else TransactionType.EXPENSE,
                listOf("Food", "Transport", "Shopping", "Bills", "Salary")[i % 5], listOf(bank, "card", "upi")[i % 3],
                today.minusDays(i.toLong()).toEpochDay(), note = "Synthetic entry $i"
            )
        }
        val group = FriendGroup(
            "g", groupName, listOf("You", "Asha", "Ben"),
            expenses = (0 until 3).map {
                SharedExpense("e$it", "Dinner $it", 300_000, "You", listOf("You", "Asha", "Ben"), today.minusDays(it.toLong()).toEpochDay())
            }
        )
        return FinanceState(currencyCode = "INR", financialAccounts = accounts, transactions = transactions, groups = listOf(group))
    }

    @Test fun `default results fit the default on device context`() {
        val limit = assistantToolResultLimit(4_096, 384, AssistantPrompt.systemPrompt(AssistantToolSet.CORE).length + 200)
        val state = ledger()
        FinanceAssistantTools.TOOL_NAMES.forEach { name ->
            val size = FinanceAssistantTools({ state }).execute(name, JSONObject()).resultJson.length
            assertTrue("$name returned $size characters, limit $limit", size <= limit)
        }
    }

    @Test fun `long notes still fit the smallest context`() {
        val state = ledger().let { it.copy(transactions = it.transactions.map { t -> t.copy(note = "long words ".repeat(100)) }) }
        val limit = assistantToolResultLimit(4_096, 384, AssistantPrompt.systemPrompt(AssistantToolSet.CORE).length + 200)
        val size = FinanceAssistantTools({ state }).execute("find_activity", JSONObject()).resultJson.length
        assertTrue("$size characters, limit $limit", size <= limit)
    }

    @Test fun `a tool result leaves room in a four thousand token window`() {
        val prompt = AssistantPrompt.systemPrompt(AssistantToolSet.CORE)
        val tools = AssistantToolDefinitions.responsesTools(AssistantToolDefinitions.definitions(AssistantToolSet.CORE))
        val limit = assistantToolResultLimit(4_096, 384, prompt.length + tools.length)
        // Prompt, tools and one full tool result must fit in the window with the reply room to spare.
        assertTrue("limit $limit", (prompt.length + tools.length + limit) / 4 + 384 < 4_096)
    }

    @Test fun `tool results are sized to the session context`() {
        val limit = assistantToolResultLimit(contextTokens = 4_096, maxOutputTokens = 384, systemPromptCharacters = 3_000)
        assertTrue(limit < 20_000)
        assertEquals((((4_096 - 384) * 4) - 3_000) / 2, limit)
        val large = org.json.JSONObject().put("status", "OK").put("tool", "find_activity").put("data", "x".repeat(limit)).toString()
        val delivered = org.json.JSONObject(compactAssistantToolResult(large, limit))
        assertEquals("ERROR", delivered.getString("status"))
        assertEquals("RESULT_TOO_LARGE", delivered.getJSONObject("error").getString("code"))
        assertEquals(20_000, assistantToolResultLimit(16_384, 384, 3_000))
    }
}
