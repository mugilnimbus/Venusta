package com.venusta.app.assistant

import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.TransactionType
import com.venusta.app.data.incomeCategories
import com.venusta.app.ledger.accountBalances
import com.venusta.app.ledger.amountOwedToUser
import com.venusta.app.ledger.availableExpenseCategories
import com.venusta.app.ledger.investmentSummaries
import com.venusta.app.ledger.loanBalanceWithAccruedInterest
import com.venusta.app.ledger.money
import com.venusta.app.ledger.nextLoanDue
import com.venusta.app.ledger.personalNetWorth
import com.venusta.app.ledger.totalGroupPayables
import com.venusta.app.ledger.totalLoanLiabilities
import java.time.LocalDate
import java.time.ZoneId
import org.json.JSONObject

/** What the model is told: the rules, a picture of the ledger, and the screen the user is on. */
object AssistantPrompt {
    /**
     * The system prompt (ADR 0012): rules only. The tools reach the model
     * through the engine's tools field, and the ledger overview is the chat's first message.
     */
    private val SYSTEM_PROMPT = """
        You are Venusta's finance assistant.
        Each user turn has user_message, and when present ledger_update and app_events: what changed since your last reply.
        Answer questions about the user's money only from tool results, and copy amounts exactly. After a tool succeeds, answer the user in plain text. After a retryable error, call the tool again with the correction.
        Each add tool prepares a card; the user saves it. To record money, call one add tool per entry. Each item the user names is its own entry with its own amount; never add amounts together. Example: "tea 2 and cake 4" is add_expense amount 2, then add_expense amount 4. The user confirms each card, so never say saved or done.
        When the user corrects a card, call the add tool again with the corrected values; a change exists only after a tool call.
        To change or remove a saved entry, first find it with find_activity or get_details, then use its ref.
        Every change can be undone from the chat. Sign-in, server, sync, backups, app lock and erasing data stay with the user; you cannot move real money.
        In a follow-up, "it", "he" or "that" is the thing or person in your last reply; answer about that one only.
        If a required detail is missing, ask one short question. For a greeting, reply without numbers.
        Dates are YYYY-MM-DD; leave a date out for today. A date without a year is in today's year. Use the account, loan and category names in the ledger overview.
    """.trimIndent()

    /** The prompt for a tool set: the core set cannot change saved entries, and says where that is done. */
    fun systemPrompt(toolSet: AssistantToolSet): String =
        if (toolSet == AssistantToolSet.FULL) SYSTEM_PROMPT
        else SYSTEM_PROMPT.lines()
            .filterNot { it.startsWith("To change or remove a saved entry") }
            .flatMap { line -> if (line.startsWith("Every change can be undone")) listOf(CORE_SCOPE_LINE, line) else listOf(line) }
            .joinToString("\n")

    /** The version of the system prompt; every turn trace records it (AI-02). */
    const val PROMPT_VERSION = 9

    private const val CORE_SCOPE_LINE =
        "On this phone you add entries and look things up. To change or delete a saved entry, a budget or a setting, " +
            "reply final: the server assistant or the app can do it."

    /**
     * A compact, app-calculated picture of the ledger for the start of a conversation, so the model
     * knows which accounts, loans and investments exist and can tell what the user means.
     * Every amount is final; the model copies it and never recalculates.
     */
    fun ledgerOverview(state: FinanceState, today: LocalDate): String {
        val money = { minor: Long -> toolMoney(minor, state.currencyCode) }
        val balances = accountBalances(state, today)
        val active = state.financialAccounts.filter { it.active }
        val available = state.financialAccounts.filter { it.nature.name == "ASSET" && it.liquidity.name == "LIQUID" }.sumOf { balances[it.id] ?: 0L }
        val cardDebt = active.filter { it.type == FinancialAccountType.CREDIT_CARD }.sumOf { (balances[it.id] ?: 0L).coerceAtLeast(0L) }
        val accounts = active.listed(30, "accounts") { account ->
            val balance = balances[account.id] ?: 0L
            if (account.type == FinancialAccountType.CREDIT_CARD) "${account.name} (credit card) owes ${money(balance.coerceAtLeast(0L))}"
            else "${account.name} (${account.type.label.lowercase()}) ${money(balance)}"
        }
        val loans = state.loans.mapNotNull { loan ->
            val outstanding = loanBalanceWithAccruedInterest(loan, state, today)
            if (outstanding <= 0L) null else buildString {
                append(if (loan.direction == LoanDirection.BORROWED) "owe ${loan.counterparty} " else "${loan.counterparty} owes ")
                append(money(outstanding))
                nextLoanDue(loan, state)?.let { append(", due ").append(it) }
            }
        }.listed(20, "loans") { it }
        val investments = investmentSummaries(state, today).filterNot { it.investment.archived }
            .listed(20, "investments") { "${it.investment.name} ${money(it.currentValueMinor)}" }
        val income = (incomeCategories + state.categories.filter { it.active && it.type == TransactionType.INCOME }.map { it.name })
            .distinctBy { it.lowercase() }
        return listOf(
            "As of $today. Amounts are final.",
            "Totals: available ${money(available)}; net worth ${money(personalNetWorth(state, today))}; owed to you ${money(amountOwedToUser(state, today))}; " +
                "you owe ${money(totalGroupPayables(state) + totalLoanLiabilities(state, today) + cardDebt)}",
            "Accounts: ${accounts.ifBlank { "none" }}",
            "Loans: ${loans.ifBlank { "none" }}",
            "Investments: ${investments.ifBlank { "none" }}",
            "Groups: ${state.groups.listed(20, "groups") { it.name }.ifBlank { "none" }}",
            "Expense categories: ${state.availableExpenseCategories().listed(40, "categories") { it }}",
            "Income categories: ${income.listed(20, "categories") { it }}"
        ).joinToString("\n")
    }

    /**
     * Joins at most [limit] items. When some are left out, it says how many, so the model does not
     * take a shortened list as the whole ledger and reads the rest with get_details.
     */
    internal fun <T> List<T>.listed(limit: Int, what: String, show: (T) -> String): String {
        val shown = take(limit).joinToString("; ", transform = show)
        return if (size <= limit) shown else "$shown; and ${size - limit} more $what (not listed; use get_details)"
    }

    fun contextJson(state: FinanceState, screen: String, today: LocalDate, pendingSyncCount: Int): String = JSONObject()
        .put("today", today.toString())
        .put("timezone", ZoneId.systemDefault().id)
        .put("currency", state.currencyCode)
        .put("screen", screen.take(80))
        .put("pendingSyncCount", pendingSyncCount.coerceAtLeast(0))
        .toString()
}
