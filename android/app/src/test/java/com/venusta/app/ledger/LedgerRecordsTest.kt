package com.venusta.app.ledger

import com.venusta.app.data.Budget
import com.venusta.app.data.ExchangeRate
import com.venusta.app.data.FinanceRepository
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.SharedExpense
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionType
import com.venusta.app.eval.EvalLedger
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LedgerRecordsTest {
    private val before = EvalLedger.state.copy(budgets = listOf(Budget("Food", 30_000)))
    private val start = LocalDate.of(2026, 3, 1)
    private val bank = FinancialAccount("acc-b", "Bank", FinancialAccountType.BANK, openingBalanceMinor = 100_000, openingEpochDay = start.toEpochDay())
    private fun spend(id: String, day: LocalDate, minor: Long) = Transaction(id, minor, TransactionType.EXPENSE, "Food", "acc-b", day.toEpochDay())
    private val state = FinanceState(financialAccounts = listOf(bank), transactions = listOf(spend("t1", start.plusDays(4), 15_000)))

    @Test fun `an edit a delete and an add all come back`() {
        val after = before.copy(
            transactions = before.transactions.map { if (it.id == "d5") it.copy(amountMinor = 2_800) else it }.filterNot { it.id == "d6" },
            budgets = before.budgets + Budget("Transport", 8_000)
        )
        val changes = LedgerRecords.diff(before, after)
        assertEquals(setOf("TRANSACTION" to "d5", "TRANSACTION" to "d6", "BUDGET" to FinanceRepository.stableId("budget:Transport")), changes.map { it.type to it.id }.toSet())

        val restore = LedgerRecords.restore(LedgerRecords.decode(LedgerRecords.encode(changes)), after)!!
        assertEquals(3, restore.operations.size)
        assertTrue(LedgerRecords.diff(before, restore.transform(after)).isEmpty())
    }

    @Test fun `a shared expense comes back inside its group`() {
        val expense = SharedExpense("e1", "Pizza", 2_000, "You", listOf("You", "Alex"), EvalLedger.today.toEpochDay())
        val after = before.copy(groups = before.groups.map { it.copy(expenses = listOf(expense)) })
        val changes = LedgerRecords.diff(before, after)
        assertEquals(listOf("GROUP_EXPENSE"), changes.map { it.type })
        assertEquals("grp-flat", changes.single().scopeId)
        val undone = LedgerRecords.restore(changes, after)!!.transform(after)
        assertTrue(undone.groups.single().expenses.isEmpty())
    }

    @Test fun `a record changed again since is never overwritten`() {
        val after = before.copy(transactions = before.transactions.map { if (it.id == "d5") it.copy(amountMinor = 2_800) else it })
        val changes = LedgerRecords.diff(before, after)
        val later = after.copy(transactions = after.transactions.map { if (it.id == "d5") it.copy(note = "edited later") else it })
        assertNull(LedgerRecords.restore(changes, later))
    }

    @Test fun `exchange rates are ledger records for undo`() {
        val before = FinanceState()
        val after = before.copy(exchangeRates = listOf(ExchangeRate("xr-1", 1, "EUR", "INR", "90")))
        assertEquals(listOf("EXCHANGE_RATE"), LedgerRecords.diff(before, after).map { it.type })
    }

    @Test fun `diff encodes only changed records`() {
        val after = state.copy(transactions = state.transactions + spend("t9", start, 5))
        assertEquals(listOf("t9"), LedgerRecords.diff(state, after).map { it.id })
        assertTrue(LedgerRecords.diff(state, state.copy()).isEmpty())
    }
}
