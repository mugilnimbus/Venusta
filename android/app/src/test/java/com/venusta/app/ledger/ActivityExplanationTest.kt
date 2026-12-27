package com.venusta.app.ledger

import com.venusta.app.data.AccountTransfer
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.FriendGroup
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanCashTreatment
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanPayment
import com.venusta.app.data.LoanPlanType
import com.venusta.app.data.SharedExpense
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionType
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActivityExplanationTest {
    private val today = LocalDate.of(2026, 8, 18)
    private val loanDay = LocalDate.of(2026, 8, 16)
    private fun oldEmi(
        treatment: LoanCashTreatment = LoanCashTreatment.LIABILITY_ONLY,
        cashMinor: Long = 0,
        reconciledMinor: Long? = 93_017
    ) = Loan(
        id = "old-emi", counterparty = "Bank", direction = LoanDirection.BORROWED,
        principalMinor = 400_000, account = "Bank", startEpochDay = LocalDate.of(2025, 2, 1).toEpochDay(),
        planType = LoanPlanType.EMI, annualInterestBps = 840, termMonths = 23, dueDay = 1,
        monthlyPaymentMinor = 18_879, firstDueEpochDay = LocalDate.of(2025, 3, 1).toEpochDay(),
        cashTreatment = treatment, initialCashImpactMinor = cashMinor,
        reconciledBalanceMinor = reconciledMinor, reconciledEpochDay = reconciledMinor?.let { loanDay.toEpochDay() }
    )

    @Test fun `expense explains real world result and current cycle`() {
        val expense = Transaction(
            id = "expense-1",
            amountMinor = 200,
            type = TransactionType.EXPENSE,
            category = "Fun",
            account = "Bank",
            epochDay = LocalDate.of(2026, 8, 14).toEpochDay(),
            note = "Arcade"
        )
        val state = FinanceState(monthStartDay = 5, transactions = listOf(expense))
        val details = explainActivity(financeActivity(PersonalBook(state)).single(), PersonalBook(state), today)

        assertTrue(details.summary.contains("paid for this from Bank"))
        assertEquals("Cash change", details.headlineLabel)
        assertEquals(-200L, details.headlineAmountMinor)
        assertTrue(details.sections.any { it.title == "What changed on Home" })
        assertTrue(details.sections.flatMap { it.lines }.any { it.label == "Current Spent" && it.amountMinor == 200L })
        assertFalse(details.sections.flatMap { it.lines }.first { it.label == "Current Spent" }.showSign)
    }

    @Test fun `transaction detail shows exact recorded time`() {
        val expense = Transaction(
            id = "timed",
            amountMinor = 500,
            type = TransactionType.EXPENSE,
            category = "Food",
            account = "Bank",
            epochDay = today.toEpochDay(),
            minuteOfDay = 17 * 60 + 42
        )

        val details = explainActivity(financeActivity(PersonalBook(FinanceState(transactions = listOf(expense)))).single(), PersonalBook(FinanceState(transactions = listOf(expense))), today)

        assertTrue(details.subtitle.endsWith("• 17:42"))
        assertEquals("17:42", details.sections.flatMap { it.lines }.first { it.label == "Time" }.explanation)
    }

    @Test fun `transfer explains why totals do not change`() {
        val transfer = AccountTransfer(
            id = "transfer-1",
            amountMinor = 5_000,
            fromAccount = "Bank",
            toAccount = "Cash",
            epochDay = today.toEpochDay()
        )
        val state = FinanceState(transfers = listOf(transfer))
        val details = explainActivity(financeActivity(PersonalBook(state)).single(), PersonalBook(state), today)

        assertTrue(details.summary.contains("did not change"))
        assertEquals("Amount moved", details.headlineLabel)
        assertFalse(details.headlineShowSign)
        assertTrue(details.sections.flatMap { it.lines }.any { it.label == "Overall balance" && it.amountMinor == 0L })
    }

    @Test fun `paid shared expense separates cash share and group balance`() {
        val entry = SharedExpense(
            id = "dinner-1",
            title = "Dinner",
            amountMinor = 3_000,
            paidBy = "You",
            participants = listOf("You", "Friend"),
            epochDay = today.toEpochDay(),
            category = "Food",
            account = "Bank"
        )
        val state = FinanceState(
            ownerName = "You",
            groups = listOf(FriendGroup("group-1", "Trip", listOf("You", "Friend"), expenses = listOf(entry)))
        )
        val details = explainActivity(financeActivity(PersonalBook(state)).single(), PersonalBook(state), today)
        val lines = details.sections.flatMap { it.lines }

        assertTrue(details.summary.contains("paid the full group expense"))
        assertEquals(-1_500L, details.headlineAmountMinor)
        assertTrue(lines.any { it.label == "Overall balance" && it.amountMinor == -3_000L })
        assertTrue(lines.any { it.label == "Group balance" && it.amountMinor == 1_500L })
        assertTrue(lines.any { it.label == "Personal" && it.amountMinor == -1_500L })
    }

    @Test fun `activity explanation shows debt only cash boundary`() {
        val loan = oldEmi()
        val state = FinanceState(loans = listOf(loan), loanPayments = historicalLoanPayments(loan, 18, loanDay))
        val activity = financeActivity(PersonalBook(state)).first { it.loanId == loan.id && it.loanPaymentId == null }
        val details = explainActivity(activity, PersonalBook(state), loanDay)

        assertTrue(details.sections.flatMap { it.lines }.any { it.label == "Overall balance" && it.amountMinor == 0L })
        assertTrue(details.summary.contains("without adding old borrowed money"))
        assertTrue(details.sections.flatMap { it.lines }.any { it.label == "Still owed" && it.amountMinor == 93_017L })
    }

    @Test fun `a repayment changes personal only by its interest`() {
        val loan = Loan("l", "Bank", LoanDirection.BORROWED, 50_000, "Bank", loanDay.toEpochDay())
        val state = FinanceState(loans = listOf(loan), loanPayments = listOf(LoanPayment("p", "l", 11_000, 10_000, 1_000, "Bank", today.toEpochDay())))
        val book = PersonalBook(state)
        val lines = explainActivity(financeActivity(book).first { it.loanPaymentId == "p" }, book, today).sections.flatMap { it.lines }
        assertEquals(-11_000L, lines.first { it.label == "Overall balance" }.amountMinor)
        assertEquals(-1_000L, lines.first { it.label == "Personal" }.amountMinor)
    }

    @Test fun `borrowed cash does not change personal`() {
        val state = FinanceState(loans = listOf(Loan("l", "Bank", LoanDirection.BORROWED, 50_000, "Bank", loanDay.toEpochDay())))
        val book = PersonalBook(state)
        val lines = explainActivity(financeActivity(book).single(), book, today).sections.flatMap { it.lines }
        assertEquals(50_000L, lines.first { it.label == "Overall balance" }.amountMinor)
        assertEquals(0L, lines.first { it.label == "Personal" }.amountMinor)
    }

    private val abroad = FinanceState(currencyCode = "EUR", financialAccounts = listOf(
        FinancialAccount("eur", "Irish bank", FinancialAccountType.BANK), FinancialAccount("inr", "Indian bank", FinancialAccountType.BANK, currencyCode = "INR")
    ))
    private fun linesOf(state: FinanceState) = PersonalBook(state).let { book -> explainActivity(financeActivity(book).single(), book, today).sections.flatMap { it.lines } }

    @Test fun `an expense abroad is explained in rupees only`() {
        val lines = linesOf(abroad.copy(transactions = listOf(Transaction("t", 50_000, TransactionType.EXPENSE, "Food", "inr", today.toEpochDay()))))
        listOf("Indian bank balance", "Overall balance", "Personal").forEach { label ->
            assertEquals(label, -50_000L to "INR", lines.first { it.label == label }.let { it.amountMinor to it.currencyCode })
        }
    }

    @Test fun `a transfer between currencies shows its own rate and the change in each currency`() {
        val lines = linesOf(abroad.copy(transfers = listOf(AccountTransfer("t", 100_000, "eur", "inr", today.toEpochDay(), receivedMinor = 9_025_000))))
        assertTrue("1 EUR = 90.25 INR" in lines.first { it.label == "Exchange rate" }.explanation)
        assertEquals(-100_000L to "EUR", lines.first { it.label == "Overall balance in EUR" }.let { it.amountMinor to it.currencyCode })
        assertEquals(9_025_000L to "INR", lines.first { it.label == "Overall balance in INR" }.let { it.amountMinor to it.currencyCode })
        assertEquals(0L, lines.first { it.label == "Personal" }.amountMinor)
    }
}
