package com.venusta.app

import com.venusta.app.data.BalanceCheck
import com.venusta.app.data.FinanceState
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.time.LocalDate
import java.time.YearMonth

/**
 * Balance checks, tracking start and month locks (docs/MONEY_MODEL.md section 8; rules M-06, M-09, M-14).
 */

/** What a balance check found: [differenceMinor] = stated − app, so a positive difference means the app is missing money in. */
data class BalanceCheckResult(val check: BalanceCheck, val appMinor: Long, val differenceMinor: Long) {
    val agrees: Boolean get() = differenceMinor == 0L
}

/** Compares a check with the app's balance on its date. It changes nothing (M-09). */
fun balanceCheckResult(state: FinanceState, check: BalanceCheck): BalanceCheckResult {
    val app = accountBalances(state, LocalDate.ofEpochDay(check.epochDay))[check.accountId] ?: 0L
    return BalanceCheckResult(check, app, Math.subtractExact(check.statedMinor, app))
}

/** Every check, newest first. */
fun balanceCheckResults(state: FinanceState): List<BalanceCheckResult> =
    state.balanceChecks.sortedByDescending { it.epochDay }.map { balanceCheckResult(state, it) }

/**
 * Moves an account's tracking start to [newStart] (M-06, section 8 "Adding older history later"). The balance on the
 * old start is kept as a balance check, so the user can enter the older entries and then take the opening from it
 * with [openingFromCheck]. Returns null when [newStart] is not before the current start.
 */
fun moveTrackingStart(state: FinanceState, accountId: String, newStart: LocalDate, checkId: String): FinanceState? {
    val account = state.financialAccounts.firstOrNull { it.id == accountId } ?: return null
    val oldStart = account.openingEpochDay ?: return null
    if (newStart.toEpochDay() >= oldStart) return null
    val atOldStart = accountBalances(state, LocalDate.ofEpochDay(oldStart))[accountId] ?: 0L
    val check = BalanceCheck(checkId, accountId, oldStart, atOldStart, "Balance at the earlier tracking start")
    return state.copy(
        financialAccounts = state.financialAccounts.map { if (it.id == accountId) it.copy(openingEpochDay = newStart.toEpochDay()) else it },
        balanceChecks = listOf(check) + state.balanceChecks
    )
}

/**
 * The opening balance that makes [check] agree, when the check is on or after the account's tracking start.
 * Null when it is not possible: the check is before the start, or the opening would be negative.
 */
fun openingFromCheck(state: FinanceState, check: BalanceCheck): FinanceState? {
    val account = state.financialAccounts.firstOrNull { it.id == check.accountId } ?: return null
    if ((account.openingEpochDay ?: Long.MIN_VALUE) > check.epochDay) return null
    val opening = Math.addExact(account.openingBalanceMinor, balanceCheckResult(state, check).differenceMinor)
    if (opening < 0) return null
    return state.copy(financialAccounts = state.financialAccounts.map { if (it.id == account.id) it.copy(openingBalanceMinor = opening) else it })
}

// ---------------------------------------------------------------- month lock (M-14)

fun isMonthLocked(state: FinanceState, epochDay: Long): Boolean {
    val month = YearMonth.from(LocalDate.ofEpochDay(epochDay)).toString()
    return state.monthLocks.any { it.month == month }
}

private val lockJson = Json { ignoreUnknownKeys = true }
private val DATE_FIELDS = listOf("epochDay", "startEpochDay", "openingEpochDay")

/** The record's own date, from its JSON (the first of epochDay, startEpochDay, openingEpochDay). */
private fun recordDay(raw: String?): Long? {
    val obj: JsonObject = raw?.let { runCatching { lockJson.parseToJsonElement(it).jsonObject }.getOrNull() } ?: return null
    return DATE_FIELDS.firstNotNullOfOrNull { obj[it]?.jsonPrimitive?.longOrNull }
}

/**
 * The first change from [before] to [after] that adds, edits or deletes a record dated in a month locked in [before],
 * or null. Locks themselves can always change, so a month can be unlocked.
 */
fun lockedMonthChange(before: FinanceState, after: FinanceState): RecordChange? =
    lockedMonthChange(before, LedgerRecords.diff(before, after))

/** The first of [changes] (made to [before]) that touches a month locked in [before], or null. */
fun lockedMonthChange(before: FinanceState, changes: List<RecordChange>): RecordChange? {
    if (before.monthLocks.isEmpty()) return null
    return changes.firstOrNull { change ->
        change.type !in FREE_IN_LOCKED_MONTHS && postsSomething(change) &&
            (recordDay(change.before)?.let { isMonthLocked(before, it) } == true || recordDay(change.after)?.let { isMonthLocked(before, it) } == true)
    }
}

/** Locks and balance checks post nothing (M-09), so they stay free in a locked month. */
private val FREE_IN_LOCKED_MONTHS = setOf("MONTH_LOCK", "BALANCE_CHECK")
private val ACCOUNT_POSTING_FIELDS = listOf("openingBalanceMinor", "openingEpochDay", "currencyCode", "nature")

/** An account edit posts something only when its opening or its currency changes; a rename does not. */
private fun postsSomething(change: RecordChange): Boolean {
    if (change.type != "FINANCIAL_ACCOUNT" || change.before == null || change.after == null) return true
    fun fields(raw: String) = lockJson.parseToJsonElement(raw).jsonObject.let { obj -> ACCOUNT_POSTING_FIELDS.map { obj[it] } }
    return fields(change.before) != fields(change.after)
}

// ---------------------------------------------------------------- monthly statement (Issue #34)

/** One line of a statement: the entry, and how much it changed the account (positive = more held, or more owed). */
data class StatementLine(val epochDay: Long, val description: String, val changeMinor: Long)

/** One account for one month: balance before, the entries in date order, balance after. In the account's own currency. */
data class AccountStatement(
    val accountId: String,
    val month: YearMonth,
    val currencyCode: String,
    val openingMinor: Long,
    val lines: List<StatementLine>,
    val closingMinor: Long
)

/** The statement from the postings (M-04). Null when the account is unknown or the ledger cannot be converted. */
fun accountStatement(state: FinanceState, accountId: String, month: YearMonth, conversion: LedgerConversion = ledgerConversion(state)): AccountStatement? {
    val ledgerId = conversion.accountIdForAccount[accountId] ?: return null
    val account = conversion.accounts.firstOrNull { it.id == ledgerId } ?: return null
    val first = month.atDay(1).toEpochDay()
    val last = month.atEndOfMonth().toEpochDay()
    val opening = account.normalBalance(conversion.postedBalance(ledgerId, first - 1))
    val lines = conversion.transactions.asSequence()
        .filter { it.moment.epochDay in first..last }
        .mapNotNull { tx ->
            val change = tx.postings.filter { it.accountId == ledgerId }.fold(0L) { sum, p -> Math.addExact(sum, p.amount.minor) }
            if (change == 0L) null else StatementLine(tx.moment.epochDay, tx.description, account.normalBalance(change))
        }
        .toList()
    val closing = lines.fold(opening) { sum, line -> Math.addExact(sum, line.changeMinor) }
    return AccountStatement(accountId, month, account.currency.code, opening, lines, closing)
}
