package com.venusta.app.edits

import com.venusta.app.data.BusinessLedgerScope
import com.venusta.app.data.EntryAttachment
import com.venusta.app.data.Investment
import com.venusta.app.data.InvestmentAccount
import com.venusta.app.data.InvestmentAccountType
import com.venusta.app.data.InvestmentEntry
import com.venusta.app.data.InvestmentEntryType
import com.venusta.app.data.InvestmentKind
import com.venusta.app.data.InvestmentValuation
import com.venusta.app.ledger.accountAmount
import com.venusta.app.ledger.homeCurrency
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.util.UUID

/** Investments and businesses with their accounts, entries and valuations. */
class InvestmentEdits(private val ledger: LedgerWriter) {
    fun saveInvestment(
        id: String? = null,
        name: String,
        kind: InvestmentKind,
        ownershipBps: Int,
        startDate: LocalDate,
        description: String,
        ledgerScope: BusinessLedgerScope = BusinessLedgerScope.WHOLE_COMPANY
    ) {
        val clean = name.trim()
        if (clean.isBlank() || clean.length > 120 || ownershipBps !in 1..10_000) return
        val old = id?.let { key -> ledger.state.investments.firstOrNull { it.id == key } }
        val item = Investment(
            id = id ?: UUID.randomUUID().toString(),
            name = clean,
            kind = kind,
            ownershipBps = ownershipBps,
            startEpochDay = startDate.toEpochDay(),
            description = description.trim().take(2_000),
            archived = old?.archived ?: false,
            ledgerScope = ledgerScope
        )
        val defaultAccount = if (id == null && kind == InvestmentKind.STARTUP) InvestmentAccount(UUID.randomUUID().toString(), item.id, "Business bank", InvestmentAccountType.BANK) else null
        val operations = buildList {
            add(saved("INVESTMENT", item.id, item))
            defaultAccount?.let { add(saved("INVESTMENT_ACCOUNT", it.id, it)) }
        }
        ledger.update(operations) { current ->
            current.copy(
                investments = listOf(item) + current.investments.filterNot { it.id == item.id },
                investmentAccounts = listOfNotNull(defaultAccount) + current.investmentAccounts
            )
        }
    }

    fun setInvestmentArchived(id: String, archived: Boolean) {
        val item = ledger.state.investments.firstOrNull { it.id == id } ?: return
        val updated = item.copy(archived = archived)
        ledger.update(listOf(saved("INVESTMENT", updated.id, updated))) { current ->
            current.copy(investments = listOf(updated) + current.investments.filterNot { it.id == updated.id })
        }
    }

    /** Deletes the workspace and every child ledger object in one local transaction/outbox batch. */
    fun deleteInvestment(id: String) {
        val accounts = ledger.state.investmentAccounts.filter { it.investmentId == id }
        val entries = ledger.state.investmentEntries.filter { it.investmentId == id }
        val valuations = ledger.state.investmentValuations.filter { it.investmentId == id }
        val operations = buildList {
            entries.forEach { add(deleted("INVESTMENT_ENTRY", it.id)) }
            valuations.forEach { add(deleted("INVESTMENT_VALUATION", it.id)) }
            accounts.forEach { add(deleted("INVESTMENT_ACCOUNT", it.id)) }
            // Parent last avoids exposing orphaned remote children between bounded batches.
            add(deleted("INVESTMENT", id))
        }
        ledger.update(operations) { current -> current.copy(
            investments = current.investments.filterNot { it.id == id },
            investmentAccounts = current.investmentAccounts.filterNot { it.investmentId == id },
            investmentEntries = current.investmentEntries.filterNot { it.investmentId == id },
            investmentValuations = current.investmentValuations.filterNot { it.investmentId == id }
        ) }
    }

    fun saveInvestmentAccount(id: String? = null, investmentId: String, name: String, type: InvestmentAccountType) {
        val clean = name.trim()
        if (clean.isBlank() || clean.length > 80 || ledger.state.investments.none { it.id == investmentId }) return
        val old = id?.let { key -> ledger.state.investmentAccounts.firstOrNull { it.id == key } }
        val item = InvestmentAccount(id ?: UUID.randomUUID().toString(), investmentId, clean, type, old?.active ?: true)
        ledger.update(listOf(saved("INVESTMENT_ACCOUNT", item.id, item))) { current ->
            current.copy(investmentAccounts = listOf(item) + current.investmentAccounts.filterNot { it.id == item.id })
        }
    }

    fun setInvestmentAccountActive(id: String, active: Boolean) {
        val item = ledger.state.investmentAccounts.firstOrNull { it.id == id } ?: return
        val updated = item.copy(active = active)
        ledger.update(listOf(saved("INVESTMENT_ACCOUNT", updated.id, updated))) { current ->
            current.copy(investmentAccounts = listOf(updated) + current.investmentAccounts.filterNot { it.id == updated.id })
        }
    }

    fun saveInvestmentEntry(
        id: String? = null, investmentId: String, type: InvestmentEntryType, amountMinor: Long, category: String,
        personalAccountId: String?, investmentAccountId: String?, toInvestmentAccountId: String?, basisMinor: Long,
        principalMinor: Long, counterparty: String, date: LocalDate, note: String, attachments: List<EntryAttachment> = emptyList(),
        accountAmountMinor: Long? = null
    ) {
        if (amountMinor <= 0 || basisMinor < 0 || principalMinor < 0 || basisMinor > 999_999_999_999L || principalMinor > amountMinor) return
        if (type == InvestmentEntryType.BUSINESS_TRANSFER && (investmentAccountId == null || toInvestmentAccountId == null || investmentAccountId == toInvestmentAccountId)) return
        val crossesPersonal = type in setOf(InvestmentEntryType.CONTRIBUTION, InvestmentEntryType.DIVIDEND, InvestmentEntryType.OWNER_SALARY, InvestmentEntryType.CAPITAL_RETURN, InvestmentEntryType.INVESTMENT_SALE, InvestmentEntryType.INVESTMENT_FEE)
        if (crossesPersonal && personalAccountId == null) return
        if (personalAccountId != null && accountAmount(ledger.state, personalAccountId, homeCurrency(ledger.state), amountMinor, accountAmountMinor) == null) return
        val item = InvestmentEntry(
            id ?: UUID.randomUUID().toString(), investmentId, type, amountMinor, category.trim().ifBlank { type.label }.take(80),
            personalAccountId, investmentAccountId, toInvestmentAccountId, basisMinor, principalMinor,
            counterparty.trim().take(120), date.toEpochDay(), note.trim().take(2_000), attachments.take(3),
            accountAmountMinor = accountAmountMinor
        )
        ledger.update(listOf(saved("INVESTMENT_ENTRY", item.id, item))) { current ->
            current.copy(investmentEntries = listOf(item) + current.investmentEntries.filterNot { it.id == item.id })
        }
    }

    fun deleteInvestmentEntry(id: String) {
        ledger.update(listOf(deleted("INVESTMENT_ENTRY", id))) { current ->
            current.copy(investmentEntries = current.investmentEntries.filterNot { it.id == id })
        }
    }

    fun saveInvestmentValuation(id: String? = null, investmentId: String, valueMinor: Long, date: LocalDate, note: String) {
        if (valueMinor < 0) return
        val item = InvestmentValuation(id ?: UUID.randomUUID().toString(), investmentId, valueMinor, date.toEpochDay(), note.trim().take(500))
        ledger.update(listOf(saved("INVESTMENT_VALUATION", item.id, item))) { current ->
            current.copy(investmentValuations = listOf(item) + current.investmentValuations.filterNot { it.id == item.id })
        }
    }

    fun deleteInvestmentValuation(id: String) {
        ledger.update(listOf(deleted("INVESTMENT_VALUATION", id))) { current ->
            current.copy(investmentValuations = current.investmentValuations.filterNot { it.id == id })
        }
    }
}
