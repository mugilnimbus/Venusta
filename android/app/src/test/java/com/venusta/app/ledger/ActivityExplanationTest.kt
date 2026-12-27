package com.venusta.app.ledger

import com.venusta.app.data.AccountTransfer
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FriendGroup
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanCashTreatment
import com.venusta.app.data.LoanDirection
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
        val details = explainActivity(financeActivity(state).single(), state, today)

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

        val details = explainActivity(financeActivity(FinanceState(transactions = listOf(expense))).single(), FinanceState(transactions = listOf(expense)), today)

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
        val details = explainActivity(financeActivity(state).single(), state, today)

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
        val details = explainActivity(financeActivity(state).single(), state, today)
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
        val activity = financeActivity(state).first { it.loanId == loan.id && it.loanPaymentId == null }
        val details = explainActivity(activity, state, loanDay)

        assertTrue(details.sections.flatMap { it.lines }.any { it.label == "Overall balance" && it.amountMinor == 0L })
        assertTrue(details.summary.contains("without adding old borrowed money"))
        assertTrue(details.sections.flatMap { it.lines }.any { it.label == "Still owed" && it.amountMinor == 93_017L })
    }
}
