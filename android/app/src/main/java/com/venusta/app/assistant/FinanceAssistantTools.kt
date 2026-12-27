package com.venusta.app.assistant

import com.venusta.app.data.FinanceRepository
import com.venusta.app.data.FinanceState
import com.venusta.app.data.TransactionType
import com.venusta.app.ledger.minorInput
import java.math.BigDecimal
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONObject

data class AssistantToolResult(
    val resultJson: String,
    val authoritative: Boolean = true,
    /** A prepared entry; the user saves it from a card, never the model. */
    val draft: AssistantEntryDraft? = null,
    /** Charts for the chat, one for each currency. */
    val charts: List<AssistantChart> = emptyList()
)

/**
 * Which tools a model gets. A small model on the phone gets the core set: adds and look-ups.
 * The server model gets every tool, including changes to saved entries, budgets and settings.
 */
enum class AssistantToolSet { CORE, FULL }

/**
 * Every tool the assistant can call. The look-up tools calculate all values in Venusta. The add, edit and delete
 * tools only prepare a checked change; the user confirms it on a card in the chat. change_setting
 * applies a basic setting at once and records the old value for Undo. show_chart puts a chart in the chat.
 */
class FinanceAssistantTools(
    private val currentState: () -> FinanceState,
    private val today: () -> LocalDate = { LocalDate.now() }
) {
    constructor(repository: FinanceRepository) : this({ repository.state.value })

    private val preparedAmounts = ConcurrentHashMap.newKeySet<BigDecimal>()

    /** Questions already sent back to the model once; the same answer is accepted the second time. */
    private val asked = ConcurrentHashMap.newKeySet<String>()

    fun execute(name: String, arguments: JSONObject, toolSet: AssistantToolSet = AssistantToolSet.FULL): AssistantToolResult = try {
        if (toolSet == AssistantToolSet.CORE && name in SERVER_ONLY_TOOLS) throw ToolContractException(
            "NOT_ON_THIS_PHONE",
            "$name is not available to the assistant on this phone.",
            "Return type=final and tell the user that the server assistant can do this, or that they can do it in the app.",
            retryable = false
        )
        val args = arguments.withoutNulls()
        val state = currentState()
        val day = today()
        val add = AssistantAddTools(state, day, asked)
        when (name) {
            "add_expense" -> add.addEntry(args, TransactionType.EXPENSE)
            "add_income" -> add.addEntry(args, TransactionType.INCOME)
            "add_transfer" -> add.addTransfer(args)
            "add_loan" -> add.addLoan(args)
            "add_loan_payment" -> add.addLoanPayment(args.withAlias("from", "account"))
            "add_investment" -> add.addInvestment(args)
            "add_shared_expense" -> add.addSharedExpense(args)
            "add_settlement" -> add.addSettlement(args)
            "add_schedule" -> add.addSchedule(args)
            "set_budget" -> add.setBudget(args)
            "edit_entry" -> AssistantEditTools(state, day).editEntry(args)
            "delete_entry" -> AssistantEditTools(state, day).deleteEntry(args)
            "change_setting" -> changeSetting(args, state, day)
            "find_activity" -> AssistantLookupTools(state, day).findActivity(args.withAlias("person", "text").withAlias("amount", "text"))
            "get_details" -> AssistantLookupTools(state, day).getDetails(args)
            "show_chart" -> AssistantChartTool(state, day).showChart(args)
            else -> throw ToolContractException("UNKNOWN_TOOL", "You called '$name', but that tool does not exist.", "Call one of: ${TOOL_NAMES.joinToString()}.")
        }.also { result ->
            if (result.draft != null) arguments.opt("amount")?.toString()?.toBigDecimalOrNull()?.let { preparedAmounts += it.stripTrailingZeros() }
        }
    } catch (failure: ToolContractException) {
        AssistantToolResult(assistantToolError(name, failure.code, failure.mistake, failure.correction, failure.retryable).toString(), authoritative = false)
    } catch (_: Exception) {
        AssistantToolResult(assistantToolError(
            name, "INTERNAL_TOOL_ERROR", "Venusta could not complete the validated read operation.",
            "Do not repeat the tool call. Give a brief final response saying the financial data is temporarily unavailable.", retryable = false
        ).toString(), authoritative = false)
    }

    /** Whether a card of this chat already had this amount, so a correction may repeat it. */
    fun wasPrepared(amount: String): Boolean = amount.toBigDecimalOrNull()?.let { it.stripTrailingZeros() in preparedAmounts } ?: false

    companion object {
        val TOOL_NAMES = AssistantToolDefinitions.ALL.mapTo(linkedSetOf()) { it.name }

        /** Tools only the server model gets; see [AssistantToolSet]. */
        val SERVER_ONLY_TOOLS = setOf("edit_entry", "delete_entry", "set_budget", "change_setting")
    }
}

/** An amount for the model, such as "EUR 12.00". */
internal fun toolMoney(minor: Long, currencyCode: String): String = "$currencyCode ${minorInput(minor)}"

internal fun assistantToolError(tool: String, code: String, mistake: String, correction: String, retryable: Boolean = true) = JSONObject()
    .put("status", "ERROR").put("tool", tool).put("retryable", retryable)
    .put("error", JSONObject().put("code", code).put("mistake", mistake.take(300)).put("correction", correction.take(500)))

/**
 * Largest tool result, in characters, that leaves room in the session for the
 * system prompt, the answer and the rest of the turn. About 4 characters per token.
 */
internal fun assistantToolResultLimit(contextTokens: Int, maxOutputTokens: Int, systemPromptCharacters: Int): Int =
    (((contextTokens - maxOutputTokens) * 4 - systemPromptCharacters) / 2).coerceIn(2_000, 20_000)

internal fun compactAssistantToolResult(value: String, maxCharacters: Int = 20_000): String {
    if (value.length <= maxCharacters) return value
    val tool = runCatching { JSONObject(value).optString("tool", "unknown") }.getOrDefault("unknown")
    return assistantToolError(
        tool,
        "RESULT_TOO_LARGE",
        "The requested result exceeded the safe model-context bound.",
        "Retry with a narrower date range, a more specific query, or a smaller limit."
    ).toString()
}
