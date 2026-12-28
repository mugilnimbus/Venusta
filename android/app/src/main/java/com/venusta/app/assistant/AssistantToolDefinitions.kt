package com.venusta.app.assistant

import org.json.JSONObject

/** One tool as MCP describes it: a name, what it does, and the JSON schema of its arguments. */
data class AssistantToolDefinition(val name: String, val description: String, val inputSchema: String)

/**
 * The tools the assistant offers a model. A chat gets its tool list once, when its model session opens; the
 * model engine writes the tools after the system prompt in the model's own format, and the model calls them
 * with its native tool calls (ADR 0012). A new chat (Clear session, or a switch between phone and server) gets a new list.
 */
object AssistantToolDefinitions {
    private const val TEXT = """{"type":"string"}"""
    private const val AMOUNT = """{"type":"number"}"""
    /** The model picks a category itself; asking the user for one costs a turn. A missing one gets the list back. */
    private const val CATEGORY = """{"type":"string","description":"If the user names a category, send exactly that name, also when it is new. Otherwise pick the closest from the ledger overview yourself; never ask. Meals, coffee and snacks out are Eating out; Food is groceries. If only Other would fit, send a short new name instead, such as Music."}"""
    private const val DATE = """{"type":"string","pattern":"^[0-9]{4}-[0-9]{2}-[0-9]{2}$"}"""

    private fun oneOf(vararg values: String) = """{"type":"string","enum":[${values.joinToString(",") { JSONObject.quote(it) }}]}"""

    private val PERIOD = oneOf("TODAY", "THIS_MONTH", "LAST_MONTH", "LAST_30_DAYS", "THIS_YEAR")

    /** An argument schema, written as text so its properties keep their order. */
    private fun arguments(required: List<String>, vararg properties: Pair<String, String>): String =
        """{"type":"object","properties":{${properties.joinToString(",") { (name, schema) -> "${JSONObject.quote(name)}:$schema" }}},""" +
            """"required":[${required.joinToString(",") { JSONObject.quote(it) }}],"additionalProperties":false}"""

    private fun tool(name: String, description: String, schema: String) = AssistantToolDefinition(name, description, schema)

    val ALL: List<AssistantToolDefinition> = listOf(
        tool("add_expense", "Money spent.", arguments(listOf("amount"),
            "amount" to AMOUNT, "category" to CATEGORY, "account" to TEXT, "date" to DATE, "note" to TEXT)),
        tool("add_income", "Money earned. Never borrowed money.", arguments(listOf("amount"),
            "amount" to AMOUNT, "category" to CATEGORY, "account" to TEXT, "date" to DATE, "note" to TEXT)),
        tool("add_transfer", "Money moved between the user's own accounts. received: what arrived, only when the accounts hold different currencies.", arguments(listOf("amount", "from", "to"),
            "amount" to AMOUNT, "from" to TEXT, "to" to TEXT, "received" to AMOUNT, "date" to DATE, "note" to TEXT)),
        tool("add_loan", "A loan. BORROWED: the user got money from the person and must repay. LENT: the user gave money and is owed. months or due only when the user said when it is repaid; without them it goes on the running account with that person.",
            arguments(listOf("direction", "person", "amount"),
                "direction" to oneOf("BORROWED", "LENT"), "person" to TEXT, "amount" to AMOUNT, "account" to TEXT, "date" to DATE,
                "months" to """{"type":"integer"}""", "due" to DATE, "note" to TEXT)),
        tool("add_loan_payment", "Money paid back on an existing loan, either way.", arguments(listOf("person", "amount"),
            "person" to TEXT, "amount" to AMOUNT, "account" to TEXT, "date" to DATE, "note" to TEXT)),
        tool("add_investment", "Money put into an investment, new or existing.", arguments(listOf("name", "amount"),
            "name" to TEXT, "amount" to AMOUNT, "account" to TEXT, "date" to DATE, "note" to TEXT)),
        tool("add_shared_expense", "An expense shared in a group. split_between: everyone who shares it, with \"me\" if the user does; leave it out for all members.",
            arguments(listOf("group", "title", "amount"),
                "group" to TEXT, "title" to TEXT, "amount" to AMOUNT, "paid_by" to TEXT,
                "split_between" to """{"type":"array","items":{"type":"string"}}""", "category" to TEXT, "account" to TEXT,
                "date" to DATE, "note" to TEXT)),
        tool("add_settlement", "One group member paying another back.", arguments(listOf("group", "from", "to", "amount"),
            "group" to TEXT, "from" to TEXT, "to" to TEXT, "amount" to AMOUNT, "date" to DATE)),
        tool("add_schedule", "A bill or subscription.", arguments(listOf("title", "amount"),
            "title" to TEXT, "amount" to AMOUNT, "repeats" to oneOf("monthly", "quarterly", "yearly", "weekly"), "first_due" to DATE,
            "category" to TEXT, "account" to TEXT, "note" to TEXT)),
        tool("set_budget", "A monthly spending limit for a category.", arguments(listOf("category", "amount"),
            "category" to TEXT, "amount" to AMOUNT)),
        tool("find_activity", "Past entries and totals. text matches words or an exact amount. sort=largest puts the biggest entry first. Each entry has a ref; its note is the user's own words about it.",
            // The kind is a choice for every search: left out, "largest" once meant a salary or an investment.
            arguments(listOf("kind"),
                "period" to PERIOD, "start" to TEXT, "end" to TEXT,
                "kind" to oneOf("spending", "income", "transfer", "loan", "investment", "all"), "category" to TEXT, "account" to TEXT,
                "text" to TEXT, "group_by" to oneOf("category", "account", "month"), "sort" to oneOf("newest", "largest"))),
        tool("get_details", "Details of one area. status: balances, totals and what is due. loans: who owes whom, how much and when. schedules: the next payment dates. name: one person or item; leave it out for all.",
            arguments(listOf("area"),
                "area" to oneOf("status", "loans", "cards", "schedules", "investments", "groups", "budgets", "settings"), "name" to TEXT)),
        tool("show_chart", "Draws a chart in the chat when the user asks for one. Venusta takes the values from the records, so no look-up is needed. pie: parts of a whole. line: change over time. by: only for spending and income. x: only the names to compare, such as two accounts; leave it out for all. own_numbers: only for numbers in the user's message; send labels in x, values in y.",
            arguments(listOf("type", "title", "data"),
                "type" to oneOf("bar", "line", "pie"), "title" to TEXT, "data" to oneOf(*AssistantChartTool.DATA.toTypedArray()),
                "by" to oneOf("category", "account", "month", "day"),
                "period" to PERIOD, "start" to TEXT, "end" to TEXT,
                "x" to """{"type":"array","items":{"type":"string"}}""", "y" to """{"type":"array","items":{"type":"number"}}""", "currency" to TEXT)),
        tool("edit_entry", "Change a saved entry. Send its ref and only the fields that change.",
            arguments(listOf("ref"),
                "ref" to TEXT, "amount" to AMOUNT, "category" to TEXT, "account" to TEXT, "date" to DATE, "note" to TEXT, "title" to TEXT,
                "from" to TEXT, "to" to TEXT, "person" to TEXT, "paid_by" to TEXT, "active" to """{"type":"boolean"}""")),
        tool("delete_entry", "Delete a saved entry by its ref; find it with find_activity first. The card asks the user, so never ask first.",
            arguments(listOf("ref"), "ref" to TEXT)),
        tool("change_setting", "Change a setting. A home panel setting takes on or off.",
            arguments(listOf("setting", "value"),
                "setting" to oneOf("name", "currency", "color", "mode", "month_start", "scan_mode", "cash_needed", "upcoming", "investments",
                    "balances", "credit_cards", "loans", "subscriptions", "budgets", "spending_chart"),
                "value" to TEXT))
    )

    /** The tools of a tool set: every tool on the server, the core tools on this phone. */
    fun definitions(toolSet: AssistantToolSet): List<AssistantToolDefinition> =
        if (toolSet == AssistantToolSet.FULL) ALL else ALL.filterNot { it.name in FinanceAssistantTools.SERVER_ONLY_TOOLS }

    /** The tools as the Responses API's function tools, for the engine's tools field. */
    fun responsesTools(tools: List<AssistantToolDefinition>): String = tools.joinToString(",", "[", "]") {
        """{"type":"function","name":${JSONObject.quote(it.name)},"description":${JSONObject.quote(it.description)},"parameters":${it.inputSchema}}"""
    }
}
