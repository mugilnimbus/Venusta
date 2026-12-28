package com.venusta.app.ledger

import com.venusta.app.data.AccountLiquidity
import com.venusta.app.data.AccountNature
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanEntryKind
import com.venusta.app.data.LoanPayment
import com.venusta.app.data.LoanPlanType
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionType
import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AccountStatementTest {
    private val start = LocalDate.of(2026, 3, 1)
    private val bank = FinancialAccount("acc-b", "Bank", FinancialAccountType.BANK, openingBalanceMinor = 100_000, openingEpochDay = start.toEpochDay())
    private fun spend(id: String, day: LocalDate, minor: Long) = Transaction(id, minor, TransactionType.EXPENSE, "Food", "acc-b", day.toEpochDay())
    private val ledger = FinanceState(financialAccounts = listOf(bank), transactions = listOf(spend("t1", start.plusDays(4), 15_000)))

    @Test fun `every month starts where the last one ended and ends on the balance the app shows`() {
        val book = PersonalBook(mixedLedgerState())
        book.state.financialAccounts.forEach { account ->
            var before: Long? = null
            (1..12).map { YearMonth.of(2026, it) }.forEach { month ->
                val statement = accountStatement(book, account.id, month)!!
                before?.let { assertEquals("${account.name} $month", it, statement.openingMinor) }
                assertEquals("${account.name} $month", statement.closingMinor, statement.openingMinor + statement.lines.sumOf { it.changeMinor })
                assertEquals("${account.name} $month", book.balance(account.id, month.atEndOfMonth()), statement.closingMinor)
                before = statement.closingMinor
            }
        }
    }

    /** The app keeps its lists newest first. */
    @Test fun `entries of one day stay in the order they were entered`() {
        val day = start.plusDays(4)
        val entered = ledger.copy(transactions = listOf(spend("third", day, 300), spend("second", day, 200), spend("first", day, 100)))
        assertEquals(listOf(-100L, -200L, -300L), accountStatement(PersonalBook(entered), "acc-b", YearMonth.from(day))!!.lines.map { it.changeMinor }.drop(1))

        fun money(id: String, minor: Long, kind: LoanEntryKind) = LoanPayment(id, "asha", minor, minor, 0, "acc-b", day.toEpochDay(), kind = kind)
        val asha = Loan("asha", "Asha", LoanDirection.LENT, 5_000, "acc-b", day.toEpochDay(), planType = LoanPlanType.OPEN)
        val friend = ledger.copy(loans = listOf(asha), loanPayments = listOf(money("b", 6_000, LoanEntryKind.REPAYMENT), money("a", 3_000, LoanEntryKind.ADVANCE)))
        assertEquals(listOf(5_000L, 8_000L, 2_000L), loanStatement(PersonalBook(friend), asha).map { it.owedMinor })
    }

    @Test fun `a statement goes from the balance before through the entries to the balance after`() {
        val april = ledger.copy(transactions = ledger.transactions + spend("t-apr", start.plusMonths(1).plusDays(2), 5_000))
        val march = accountStatement(PersonalBook(april), "acc-b", YearMonth.of(2026, 3))!!
        assertEquals(0L, march.openingMinor)
        assertEquals(listOf(100_000L, -15_000L), march.lines.map { it.changeMinor })
        assertEquals(85_000L, march.closingMinor)
        val next = accountStatement(PersonalBook(april), "acc-b", YearMonth.of(2026, 4))!!
        assertEquals(march.closingMinor, next.openingMinor)
        assertEquals(80_000L, next.closingMinor)
        assertNull(accountStatement(PersonalBook(april), "missing", YearMonth.of(2026, 4)))
    }

    @Test fun `a card statement shows what is owed`() {
        val card = FinancialAccount("card", "Visa", FinancialAccountType.CREDIT_CARD, openingBalanceMinor = 2_000, nature = AccountNature.LIABILITY, liquidity = AccountLiquidity.NON_LIQUID)
        val state = FinanceState(financialAccounts = listOf(bank, card), transactions = listOf(spend("t", start, 500).copy(account = "card")))
        val statement = accountStatement(PersonalBook(state), "card", YearMonth.of(2026, 3))!!
        assertEquals(listOf(2_000L, 500L, 2_500L), listOf(statement.openingMinor, statement.lines.single().changeMinor, statement.closingMinor))
    }
}
