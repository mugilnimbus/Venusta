package com.venusta.app.edits

import com.venusta.app.data.AccountLiquidity
import com.venusta.app.data.AccountNature
import com.venusta.app.data.BalanceCheck
import com.venusta.app.data.ExchangeRate
import com.venusta.app.data.FinanceRepository
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.MonthLock
import com.venusta.app.data.activeFinancialAccounts
import com.venusta.app.ledger.ledgerCurrencyCodeOrNull
import com.venusta.app.ledger.moveTrackingStart
import com.venusta.app.ledger.openingFromCheck
import com.venusta.app.ledger.parseRate
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.util.UUID

/** The user's own accounts, their balance checks, locked months and exchange rates. */
class AccountEdits(private val ledger: LedgerWriter) {
    fun saveFinancialAccount(
        id: String? = null,
        name: String,
        type: FinancialAccountType,
        openingBalanceMinor: Long = 0,
        openingDate: LocalDate? = null,
        nature: AccountNature = if (type == FinancialAccountType.CREDIT_CARD) AccountNature.LIABILITY else AccountNature.ASSET,
        liquidity: AccountLiquidity = if (nature == AccountNature.ASSET) AccountLiquidity.LIQUID else AccountLiquidity.NON_LIQUID,
        currencyCode: String? = null
    ) {
        val cleanName = name.trim()
        if (cleanName.isBlank() || cleanName.length > 80 || openingBalanceMinor < 0) return
        val existing = id?.let { accountId -> ledger.state.financialAccounts.firstOrNull { it.id == accountId } }
        if (ledger.state.financialAccounts.any { it.id != id && it.name.equals(cleanName, true) }) return
        val code = currencyCode?.trim()?.uppercase()?.takeIf { it.isNotBlank() && it != ledger.state.currencyCode }
        if (code != null && ledgerCurrencyCodeOrNull(code) == null) return
        val account = (existing ?: FinancialAccount(id ?: UUID.randomUUID().toString(), cleanName, type)).copy(
            name = cleanName, type = type, openingBalanceMinor = openingBalanceMinor, openingEpochDay = openingDate?.toEpochDay(),
            nature = nature, liquidity = if (nature == AccountNature.LIABILITY) AccountLiquidity.NON_LIQUID else liquidity,
            currencyCode = code
        )
        ledger.update(listOf(saved("FINANCIAL_ACCOUNT", account.id, account))) { current ->
            current.copy(financialAccounts = listOf(account) + current.financialAccounts.filterNot { it.id == account.id })
        }
    }

    fun setFinancialAccountActive(id: String, active: Boolean) {
        val account = ledger.state.financialAccounts.firstOrNull { it.id == id } ?: return
        if (!active && ledger.state.activeFinancialAccounts().size <= 1) return
        val updated = account.copy(active = active)
        ledger.update(listOf(saved("FINANCIAL_ACCOUNT", updated.id, updated))) { current ->
            current.copy(financialAccounts = listOf(updated) + current.financialAccounts.filterNot { it.id == updated.id })
        }
    }

    fun saveBalanceCheck(id: String?, accountId: String, date: LocalDate, statedMinor: Long, note: String = "") {
        val item = BalanceCheck(id ?: UUID.randomUUID().toString(), accountId, date.toEpochDay(), statedMinor, note.trim().take(500))
        ledger.update(listOf(saved("BALANCE_CHECK", item.id, item))) { it.copy(balanceChecks = listOf(item) + it.balanceChecks.filterNot { c -> c.id == item.id }) }
    }

    fun deleteBalanceCheck(id: String) {
        ledger.update(listOf(deleted("BALANCE_CHECK", id))) { it.copy(balanceChecks = it.balanceChecks.filterNot { c -> c.id == id }) }
    }

    /** Sets the account's opening so the check agrees (the user resolves a difference, M-09). False when not possible. */
    fun setOpeningFromCheck(check: BalanceCheck): Boolean {
        val next = openingFromCheck(ledger.state, check) ?: return false
        val account = next.financialAccounts.first { it.id == check.accountId }
        return ledger.update(listOf(saved("FINANCIAL_ACCOUNT", account.id, account))) { current ->
            current.copy(financialAccounts = current.financialAccounts.map { if (it.id == account.id) account else it })
        }
    }

    /** Moves the tracking start earlier and keeps the old start's balance as a check (section 8). False when not possible. */
    fun moveTrackingStart(accountId: String, newStart: LocalDate): Boolean {
        val next = moveTrackingStart(ledger.state, accountId, newStart, UUID.randomUUID().toString()) ?: return false
        val account = next.financialAccounts.first { it.id == accountId }
        val check = next.balanceChecks.first()
        return ledger.update(listOf(
            saved("FINANCIAL_ACCOUNT", account.id, account),
            saved("BALANCE_CHECK", check.id, check)
        )) { current ->
            current.copy(
                financialAccounts = current.financialAccounts.map { if (it.id == accountId) account else it },
                balanceChecks = listOf(check) + current.balanceChecks
            )
        }
    }

    fun lockMonth(month: YearMonth) {
        val key = month.toString()
        if (ledger.state.monthLocks.any { it.month == key }) return
        val item = MonthLock(FinanceRepository.stableId("month-lock:$key"), key, System.currentTimeMillis())
        ledger.update(listOf(saved("MONTH_LOCK", item.id, item))) { it.copy(monthLocks = listOf(item) + it.monthLocks.filterNot { l -> l.month == key }) }
    }

    fun unlockMonth(month: YearMonth) {
        val key = month.toString()
        val ids = ledger.state.monthLocks.filter { it.month == key }.map { it.id }
        if (ids.isEmpty()) return
        ledger.update(ids.map { deleted("MONTH_LOCK", it) }) { it.copy(monthLocks = it.monthLocks.filterNot { l -> l.month == key }) }
    }

    fun saveExchangeRate(date: LocalDate, base: String, quote: String, rate: String, note: String = ""): Boolean {
        val from = ledgerCurrencyCodeOrNull(base.trim().uppercase()) ?: return false
        val to = ledgerCurrencyCodeOrNull(quote.trim().uppercase()) ?: return false
        val value = parseRate(rate) ?: return false
        if (from == to) return false
        val item = ExchangeRate(UUID.randomUUID().toString(), date.toEpochDay(), from, to, value.toPlainString(), note.trim().take(500))
        return ledger.update(listOf(saved("EXCHANGE_RATE", item.id, item))) { it.copy(exchangeRates = listOf(item) + it.exchangeRates) }
    }

    fun deleteExchangeRate(id: String) {
        ledger.update(listOf(deleted("EXCHANGE_RATE", id))) { it.copy(exchangeRates = it.exchangeRates.filterNot { r -> r.id == id }) }
    }
}
