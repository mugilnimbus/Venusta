package com.venusta.app.assistant

import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FriendGroup
import com.venusta.app.ledger.parseMinor
import java.time.LocalDate
import org.json.JSONObject

internal class ToolContractException(
    val code: String,
    val mistake: String,
    val correction: String,
    val retryable: Boolean = true
) : IllegalArgumentException(mistake)

internal fun JSONObject.requireOnly(vararg allowed: String) {
    val unknown = buildList {
        val iterator = keys()
        while (iterator.hasNext()) add(iterator.next())
    }.filterNot { it in allowed }
    if (unknown.isNotEmpty()) throw ToolContractException(
        "UNKNOWN_ARGUMENT", "Unknown argument(s): ${unknown.joinToString()}.", "Allowed arguments: ${allowed.joinToString()}."
    )
}

internal fun JSONObject.optionalReference(key: String): String? {
    if (!has(key) || isNull(key)) return null
    val value = optString(key).trim()
    if (value.isBlank()) throw ToolContractException("INVALID_ARGUMENT", "$key was blank.", "Omit $key or provide a non-empty value.")
    return value
}

internal fun JSONObject.optionalDate(key: String): LocalDate? {
    val raw = optionalReference(key) ?: return null
    return runCatching { LocalDate.parse(raw) }.getOrElse {
        throw ToolContractException("INVALID_DATE", "$key '$raw' is not an ISO date.", "Send $key as YYYY-MM-DD.")
    }
}

/**
 * The dates to search. Small models fill in dates next to a named period. When one contains the other, the narrower
 * one is meant. A start of today only repeats today's date, so the period counts. The result states the range that was used.
 */
internal fun JSONObject.dateRange(today: LocalDate): Pair<LocalDate, LocalDate>? {
    val start = optionalDate("start")
    val end = optionalDate("end")
    if (start != null && end != null && end < start) throw ToolContractException("INVALID_DATE_RANGE", "end is before start.", "Use a start date on or before the end date.")
    val name = optionalReference("period")?.uppercase()?.replace(' ', '_')
    if (name == null) {
        if (start == null && end != null) throw ToolContractException("INCOMPLETE_DATE_RANGE", "end was sent without start.", "Send start and end, or a period.")
        return start?.let { it to (end ?: maxOf(it, today)) }
    }
    val period = when (name) {
        "TODAY" -> today to today
        "THIS_MONTH" -> today.withDayOfMonth(1) to today
        "LAST_MONTH" -> today.minusMonths(1).withDayOfMonth(1).let { it to it.withDayOfMonth(it.lengthOfMonth()) }
        "LAST_30_DAYS" -> today.minusDays(29) to today
        "THIS_YEAR" -> today.withDayOfYear(1) to today
        else -> throw ToolContractException("INVALID_ENUM", "period '$name' is not valid.", "Use one of: TODAY, THIS_MONTH, LAST_MONTH, LAST_30_DAYS, THIS_YEAR.")
    }
    if (start == null || start == today) return period
    val sent = start to (end ?: today)
    return when {
        sent.first <= period.first && sent.second >= period.second -> period
        sent.first >= period.first && sent.second <= period.second -> sent
        else -> throw ToolContractException(
            "CONFLICTING_DATES", "period=$name is ${period.first} to ${period.second}, but start and end say ${sent.first} to ${sent.second}.",
            "Send only period, or only start and end."
        )
    }
}

/** An amount in normal units, such as 500 or "12.50", stored as ledger hundredths. */
internal fun JSONObject.optionalAmount(key: String): Long? {
    if (!has(key) || isNull(key)) return null
    val minor = parseMinor(get(key).toString()) ?: throw ToolContractException(
        "INVALID_ARGUMENT", "$key is not an amount with at most 2 decimals.", "Send $key as a plain number such as 500 or 12.50."
    )
    if (minor < 0) throw ToolContractException("INVALID_ARGUMENT", "$key was negative.", "Send a non-negative amount.")
    return minor
}

internal fun JSONObject.optionalBoundedInt(key: String, default: Int, minimum: Int, maximum: Int): Int {
    if (!has(key) || isNull(key)) return default
    val value = runCatching { getInt(key) }.getOrElse {
        throw ToolContractException("INVALID_ARGUMENT", "$key is not an integer.", "Send $key as an integer from $minimum to $maximum.")
    }
    if (value !in minimum..maximum) throw ToolContractException(
        "OUT_OF_RANGE", "$key was $value, outside $minimum to $maximum.", "Retry with $key from $minimum to $maximum."
    )
    return value
}

/** Accepts [alias] where a small model means [name]; an extra one that repeats a sent value is dropped. */
internal fun JSONObject.withAlias(alias: String, name: String): JSONObject {
    if (!has(alias)) return this
    val copy = JSONObject(toString())
    val value = copy.remove(alias)
    if (!copy.has(name)) copy.put(name, value.toString())
    return copy
}

/** A JSON null is the same as leaving the argument out. */
internal fun JSONObject.withoutNulls(): JSONObject = JSONObject().also { copy ->
    keys().forEach { key -> if (!isNull(key)) copy.put(key, get(key)) }
}

// ---------------------------------------------------------------- names, accounts, amounts and dates

internal const val MAX_ENTRY_MINOR = 100_000_000_000L

/**
 * The items that [query] names, or all of them without a query. Case does not matter. An exact name or ID wins, so "A" finds
 * the loan with A and not the one with Sam. Otherwise a part is enough in both directions, so "Payment to Friend" finds the
 * loan with Friend. One letter is in almost every name, so it is no such part.
 */
internal fun <T> List<T>.named(query: String?, id: (T) -> String, vararg names: (T) -> String): List<T> {
    if (query == null) return this
    val wanted = query.trim().lowercase()
    fun namesOf(item: T) = names.map { it(item).trim().lowercase() }
    return filter { wanted == id(it).lowercase() || wanted in namesOf(it) }.ifEmpty {
        filter { item -> namesOf(item).any { (it.length >= 2 && it in wanted) || (wanted.length >= 2 && wanted in it) } }
    }
}

/** An empty result for a named search is a correctable mistake, not a true "none". */
internal fun <T> List<T>.requireFound(query: String?, kind: String, known: List<String>): List<T> {
    if (query == null || isNotEmpty()) return this
    val names = known.distinct().take(12)
    throw ToolContractException(
        "NOT_FOUND", "No $kind matches '$query'.",
        if (names.isEmpty()) "There is no $kind. Give a final answer saying so." else "Retry with one of: ${names.joinToString()}; or omit name to list all.",
        retryable = names.isNotEmpty()
    )
}

/** A category name from the ledger when one matches, otherwise the user's own words as a new category. */
internal fun categoryName(state: FinanceState, value: String): String =
    state.categories.firstOrNull { it.active && it.name.equals(value.trim(), true) }?.name ?: value.trim().take(80)

internal fun memberName(group: FriendGroup, value: String, state: FinanceState): String {
    val clean = value.trim()
    // Groups name the owner either by name or as "You" / "Me".
    if (clean.lowercase() in setOf("me", "i", "myself", "you", "user")) {
        group.members.firstOrNull { it.equals(state.ownerName, true) || it.equals("you", true) || it.equals("me", true) }?.let { return it }
    }
    return group.members.firstOrNull { it.equals(clean, true) } ?: throw ToolContractException(
        "NOT_FOUND", "'$clean' is not in ${group.name}.", "Use one of the members: ${group.members.joinToString()}."
    )
}

internal fun findGroup(state: FinanceState, value: String) =
    resolveReference("group", value, state.groups.map { it.id to it.name }).let { (id, _) -> state.groups.first { it.id == id } }

internal fun requiredEntryAmount(args: JSONObject): Long {
    val amount = args.optionalAmount("amount") ?: throw ToolContractException(
        "MISSING_ARGUMENT", "amount is required.", "Ask the user for the amount with a clarification, or send amount as a plain number such as 250.", retryable = false
    )
    if (amount <= 0L) throw ToolContractException("INVALID_ARGUMENT", "amount must be more than zero.", "Send the amount the user named as a positive number.")
    if (amount > MAX_ENTRY_MINOR) throw ToolContractException("OUT_OF_RANGE", "amount is unrealistically large.", "Check the amount with the user.")
    return amount
}

/** The named account, or the first active one with a warning to check it. */
internal fun entryAccount(args: JSONObject, state: FinanceState, key: String = "account"): Pair<FinancialAccount, String?> {
    val active = state.financialAccounts.filter { it.active }
    args.optionalReference(key)?.let { return resolveAccount(state, it) to null }
    // The main bank account first; the order of the list says nothing about which one the user uses most.
    val account = active.firstOrNull { it.id == DEFAULT_BANK_ACCOUNT_ID } ?: active.firstOrNull()
        ?: throw ToolContractException("NOT_FOUND", "There is no active account.", "Give a final answer asking the user to add an account.", retryable = false)
    return account to if (active.size > 1) "No account was named, so ${account.name} was chosen. Change it in Review if needed." else null
}

internal fun entryDate(args: JSONObject, today: LocalDate): LocalDate {
    val date = args.optionalDate("date") ?: today
    if (date.isAfter(today)) throw ToolContractException(
        "FUTURE_DATE", "date $date is in the future.", "Future payments belong in Scheduled payments; use today or an earlier date."
    )
    if (date.isBefore(today.minusYears(10))) throw ToolContractException("OUT_OF_RANGE", "date $date is more than 10 years ago.", "Check the date with the user.")
    return date
}

internal fun resolveAccount(state: FinanceState, value: String): FinancialAccount {
    val (id, _) = resolveReference("account", value, state.financialAccounts.filter { it.active }.map { it.id to it.name })
    return state.financialAccounts.first { it.id == id }
}

internal fun resolveReference(kind: String, value: String, values: List<Pair<String, String>>): Pair<String, String> {
    values.firstOrNull { it.first == value || it.second.equals(value, true) }?.let { return it }
    // "bank account" finds Bank, and "Bank" finds Bank account; a short name must match a whole word.
    val candidates = values.filter { (if (value.length >= 3) it.second.contains(value, true) else it.second.split(' ').any { word -> word.equals(value, true) }) || (it.second.length >= 3 && value.contains(it.second, true)) }
    if (candidates.size == 1) return candidates.single()
    if (candidates.isEmpty()) throw ToolContractException(
        "NOT_FOUND", "No $kind matches '$value'.",
        if (values.isEmpty()) "There are no ${kind}s." else "Known ${kind}s: ${values.take(12).joinToString { it.second }}.",
        retryable = values.isNotEmpty()
    )
    throw ToolContractException(
        "AMBIGUOUS_REFERENCE", "'$value' matches more than one $kind: ${candidates.take(8).joinToString { it.second }}.",
        "Retry with one exact $kind name or ID."
    )
}
