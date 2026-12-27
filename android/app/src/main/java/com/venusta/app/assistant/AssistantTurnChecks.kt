package com.venusta.app.assistant

import java.math.BigDecimal
import org.json.JSONObject

/** What a turn checks before a reply reaches the user, and the notes it sends back to the model. */

private val GREETING = Regex(
    "(hi|hello|hey|hallo|good (morning|afternoon|evening|night)|guten (morgen|tag|abend)|thanks|thank you|many thanks|danke)( there| venusta| so much| very much| a lot)?[\\s!.,]*",
    RegexOption.IGNORE_CASE
)

/** A message that is only a greeting or a thank-you asks for nothing, so its reply needs no check. "OK" is not one: it can answer a question. */
internal fun isGreeting(message: String): Boolean = GREETING.matches(message.trim())

/** The user's message is just above this one in the chat, so it is not repeated here. */
internal fun ungroundedFinalAuditRequest(): String = JSONObject()
    .put("protocol_error", "A final answer was produced before any Finance tool returned data for this turn.")
    .put(
        "instruction",
        "Re-read the last user_message and the retained conversation. If it asks about the user's finances, or to add, change or delete something, output the appropriate tool_call now; " +
            "an entry exists only after an add tool returns OK. " +
            "The Finance read tools provide data access, so never claim that access is unavailable. Names of groups, loans, accounts and investments, and saved entries to change or delete, can be looked up with a tool. Otherwise repeat your previous response."
    )
    .toString()

/** Sent once when the model asks a question before it looked anything up: the answer is often in the chat or in the records. */
internal fun ungroundedQuestionAuditRequest(): String = JSONObject(ungroundedFinalAuditRequest())
    .put("protocol_error", "You asked the user a question before any Finance tool returned data for this turn.")
    .put("follow_up", "Words such as it, he, she or that mean the person or thing in your last reply. If that answers your question, call the tool for it now instead of asking.")
    .toString()

internal fun unknownAmountRequest(): String = JSONObject()
    .put("protocol_error", "Your answer states an amount that is not in the ledger overview or in any tool result of this turn.")
    .put("instruction", "Entries can have been undone, changed or never saved, so amounts from earlier in this chat can be wrong. Call find_activity or get_details now, then answer from its result.")
    .toString()

/** Shown instead of an amount that the model gave twice without looking it up. */
internal const val UNCHECKED_AMOUNT_ANSWER = "I couldn't check that amount in your records, so I won't guess. Please ask again in other words, or look in Activity."

private val numberPattern = Regex("\\d[\\d,]*(?:\\.\\d+)?")

private fun numbersIn(text: String): Set<java.math.BigDecimal> = numberPattern.findAll(text)
    .mapNotNull { it.value.replace(",", "").toBigDecimalOrNull()?.stripTrailingZeros() }.toSet()

/** Whether every number of [message] is a whole number of [toolResults]: 60 is not in 160.00, and 12 is 12.00. */
internal fun numbersAreGrounded(message: String, toolResults: String): Boolean = numbersIn(toolResults).containsAll(numbersIn(message))

/** An amount of money: a number beside a currency symbol or code, or one with two decimals. Dates and counts are not. */
private val moneyPattern = Regex(
    "(?:[€$£¥₹]|\\b[A-Z]{3})\\s?(\\d[\\d,]*(?:\\.\\d+)?)|(\\d[\\d,]*(?:\\.\\d+)?)\\s?(?:[€$£¥₹]|[A-Z]{3}\\b)|\\b(\\d[\\d,]*\\.\\d{2})\\b"
)

/** Whether [message] states an amount of money that [known] does not contain. */
internal fun statesUnknownMoney(message: String, known: String): Boolean {
    val amounts = moneyPattern.findAll(message).map { match -> match.groupValues.drop(1).first(String::isNotEmpty) }.joinToString(" ")
    return amounts.isNotEmpty() && !numbersAreGrounded(amounts, known)
}

/** Whether the user typed every number of a chart that is not from the records. */
internal fun ownNumbersWereGiven(chart: JSONObject, userText: String): Boolean =
    chart.optString("data") != "own_numbers" || numbersAreGrounded(chart.optJSONArray("y")?.join(" ").orEmpty(), userText)

/** Sent once when the model ends the turn although its chart was refused. */
internal fun missingChartRequest(): String = JSONObject()
    .put("protocol_error", "The user sees no chart, because your show_chart call was refused.")
    .put("instruction", "Correct the show_chart call and send it again now.")
    .toString()

/** Shown when the model says twice that there is a chart and there is none. */
internal const val NO_CHART_ANSWER = "I couldn't draw that chart from your records. Please ask again, and name what to compare, such as spending by category this month."

internal fun directiveRepairRequest(failure: Throwable?): String {
    val error = jsonString(failure?.message?.take(160) ?: "Invalid assistant directive")
    val instruction = jsonString(
        "Output exactly one JSON object and nothing else. Use {\"type\":\"tool_call\",\"id\":\"1\",\"name\":\"tool\",\"arguments\":{}} " +
            "or {\"type\":\"final\",\"message\":\"answer\"} or {\"type\":\"clarification\",\"message\":\"question\"}. Retry the same request."
    )
    return "{\"protocol_error\":$error,\"instruction\":$instruction}"
}

private fun jsonString(value: String): String = buildString(value.length + 2) {
    append('"')
    value.forEach { character ->
        when (character) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\b' -> append("\\b")
            '\u000C' -> append("\\f")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (character.code < 0x20) append("\\u%04x".format(character.code)) else append(character)
        }
    }
    append('"')
}
