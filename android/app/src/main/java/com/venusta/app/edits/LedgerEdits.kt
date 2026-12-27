package com.venusta.app.edits

import com.venusta.app.data.UserResponse

/** Every way the app changes the ledger, grouped by what is changed. All of them write through one [LedgerWriter]. */
class LedgerEdits(ledger: LedgerWriter, currentUser: () -> UserResponse? = { null }, onEdited: (recordId: String) -> Unit = {}) {
    val entries = EntryEdits(ledger, onEdited)
    val budgets = BudgetEdits(ledger)
    val loans = LoanEdits(ledger)
    val schedules = ScheduleEdits(ledger)
    val accounts = AccountEdits(ledger)
    val groups = GroupEdits(ledger, currentUser)
    val investments = InvestmentEdits(ledger)
    val preferences = PreferenceEdits(ledger, currentUser)
    val cards = AssistantCardEdits(ledger, this)
}
