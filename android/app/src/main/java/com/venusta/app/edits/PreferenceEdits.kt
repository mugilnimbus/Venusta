package com.venusta.app.edits

import com.venusta.app.data.ProfilePayload
import com.venusta.app.data.AppBaseTheme
import com.venusta.app.data.AppColorTheme
import com.venusta.app.data.FinanceRepository
import com.venusta.app.data.HomePanelPreferences
import com.venusta.app.data.InvoiceScanMode
import com.venusta.app.data.PrivacyPreferences
import com.venusta.app.data.UserResponse
import com.venusta.app.ledger.ledgerCurrencyCodeOrNull
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.util.UUID

/** The profile, the look, the home panels and other choices of the user. */
class PreferenceEdits(private val ledger: LedgerWriter, private val currentUser: () -> UserResponse? = { null }) {
    fun updateOwnerName(name: String) {
        val clean = name.trim()
        if (clean.isBlank()) return
        val old = ledger.state.ownerName
        val profile = ProfilePayload(clean, ledger.state.currencyCode, ledger.state.monthStartDay)
        ledger.update(listOf(saved("PROFILE", FinanceRepository.stableId("profile"), profile))) { current ->
            current.copy(
                ownerName = clean,
                groups = current.groups.map { group ->
                    group.copy(
                        members = group.members.map { if (it == old) clean else it },
                        memberAccounts = group.memberAccounts.map { account ->
                            if (account.userId == currentUser()?.id) account.copy(displayName = clean) else account
                        },
                        expenses = group.expenses.map { expense ->
                            expense.copy(
                                paidBy = if (expense.paidBy == old) clean else expense.paidBy,
                                participants = expense.participants.map { if (it == old) clean else it }
                            )
                        },
                        settlements = group.settlements.map { settlement ->
                            settlement.copy(
                                from = if (settlement.from == old) clean else settlement.from,
                                to = if (settlement.to == old) clean else settlement.to
                            )
                        }
                    )
                }
            )
        }
    }

    /** Saves the profile currency; returns false and changes nothing for a non-ISO code. */
    fun updateCurrency(code: String): Boolean {
        val clean = ledgerCurrencyCodeOrNull(code) ?: return false
        val profile = ProfilePayload(ledger.state.ownerName, clean, ledger.state.monthStartDay)
        ledger.update(listOf(saved("PROFILE", FinanceRepository.stableId("profile"), profile))) { it.copy(currencyCode = clean) }
        return true
    }

    fun updateColorTheme(theme: AppColorTheme) {
        ledger.update { it.copy(colorTheme = theme) }
    }

    fun updateBaseTheme(theme: AppBaseTheme) {
        ledger.update { it.copy(baseTheme = theme) }
    }

    fun updateHomePanels(preferences: HomePanelPreferences) {
        ledger.update { it.copy(homePanels = preferences) }
    }

    fun updatePrivacyPreferences(preferences: PrivacyPreferences) {
        ledger.update { it.copy(privacy = preferences) }
    }

    fun updateInvoiceScanMode(mode: InvoiceScanMode) {
        ledger.update { it.copy(invoiceScanMode = mode) }
    }

    fun updateMonthStartDay(day: Int) {
        if (day !in 1..31) return
        val profile = ProfilePayload(ledger.state.ownerName, ledger.state.currencyCode, day)
        ledger.update(listOf(saved("PROFILE", FinanceRepository.stableId("profile"), profile))) {
            it.copy(monthStartDay = day)
        }
    }
}
