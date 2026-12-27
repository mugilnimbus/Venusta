package com.venusta.app.ledger

import com.venusta.app.data.AccountTransfer
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FriendGroup
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanPayment
import com.venusta.app.data.Settlement
import com.venusta.app.data.SharedExpense
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionType
import com.venusta.app.reports.ReportLineType
import com.venusta.app.reports.ReportQuery
import com.venusta.app.reports.reportLines
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FinanceSummaryTest {
    private val january = LocalDate.of(2025, 1, 15)

    @Test fun `spent and gross account out are separated without losing money`() {
        val day = LocalDate.of(2026, 8, 25)
        val state = FinanceState(
            ownerName = "You",
            transactions = listOf(
                Transaction("income", 10_000, TransactionType.INCOME, "Salary", "Bank", day.toEpochDay()),
                Transaction("personal", 5_000, TransactionType.EXPENSE, "Transport", "Bank", day.toEpochDay())
            ),
            groups = listOf(FriendGroup(
                "group", "Dinner", listOf("You", "Friend"),
                expenses = listOf(SharedExpense("shared", "Dinner", 3_000, "You", listOf("You", "Friend"), day.toEpochDay()))
            )),
            transfers = listOf(AccountTransfer("cash", 2_000, "Bank", "Cash", day.toEpochDay()))
        )
        val reports = reportLines(state, ReportQuery(day, day))

        assertEquals(6_500L, reports.sumOf { it.spendingImpactMinor })
        assertEquals(10_000L, accountOutflowMinor(state, day, day))
        assertEquals(2_000L, overallBalance(state))
    }

    @Test fun `equal split produces expected debts`() {
        val group = FriendGroup(
            id = "g", name = "Trip", members = listOf("You", "Maya", "Alex"),
            expenses = listOf(SharedExpense("e", "Dinner", 9_000, "You", listOf("You", "Maya", "Alex"), 0))
        )
        assertEquals(
            listOf("Maya" to 3_000L, "Alex" to 3_000L).toSet(),
            simplifyDebts(group).map { it.from to it.amountMinor }.toSet()
        )
        assertEquals(setOf("You"), simplifyDebts(group).map { it.to }.toSet())
    }

    @Test fun `settlement reduces debt`() {
        val group = FriendGroup(
            id = "g", name = "Trip", members = listOf("You", "Maya"),
            expenses = listOf(SharedExpense("e", "Taxi", 5_000, "You", listOf("You", "Maya"), 0)),
            settlements = listOf(Settlement("s", "Maya", "You", 1_000, 1))
        )
        assertEquals(1_500L, simplifyDebts(group).single().amountMinor)
    }

    @Test fun `remainder is conserved`() {
        val group = FriendGroup(
            id = "g", name = "Trip", members = listOf("A", "B", "C"),
            expenses = listOf(SharedExpense("e", "Snack", 100, "A", listOf("A", "B", "C"), 0))
        )
        assertEquals(0L, groupBalances(group).values.sum())
    }

    @Test fun `overall balance does not double count group receivables or payables`() {
        val state = FinanceState(
            ownerName = "You",
            transactions = listOf(
                Transaction("income", 10_000, TransactionType.INCOME, "Salary", "Bank", 1),
                Transaction("expense", 2_000, TransactionType.EXPENSE, "Food", "Bank", 2)
            ),
            groups = listOf(
                FriendGroup(
                    id = "group",
                    name = "Home",
                    members = listOf("You", "Maya"),
                    expenses = listOf(SharedExpense("rent", "Rent", 5_000, "Maya", listOf("You", "Maya"), 3))
                )
            )
        )

        assertEquals(-2_500L, totalGroupPosition(state))
        assertEquals(8_000L, overallBalance(state))
    }

    @Test fun `owner paid shared expense reduces cash by full payment and tracks receivable separately`() {
        val state = FinanceState(
            ownerName = "You",
            transactions = listOf(Transaction("opening", 8_500, TransactionType.INCOME, "Opening", "Bank", 1)),
            groups = listOf(
                FriendGroup(
                    id = "trip", name = "Trip", members = listOf("You", "Friend"),
                    expenses = listOf(SharedExpense("meal", "Meal", 1_500, "You", listOf("You", "Friend"), 2))
                )
            )
        )

        assertEquals(7_000L, overallBalance(state))
        assertEquals(750L, totalGroupPosition(state))
        assertEquals(7_000L, accountBalances(state)["Bank"])
    }

    @Test fun `unified activity includes personal and shared entries`() {
        val state = FinanceState(
            ownerName = "You",
            transactions = listOf(Transaction("meal", 1_000, TransactionType.EXPENSE, "Food", "Cash", 1)),
            groups = listOf(
                FriendGroup(
                    id = "group",
                    name = "Trip",
                    members = listOf("You", "Maya"),
                    expenses = listOf(SharedExpense("hotel", "Hotel", 6_000, "Maya", listOf("You", "Maya"), 2)),
                    settlements = listOf(Settlement("paid", "You", "Maya", 2_000, 3))
                )
            )
        )

        val activity = financeActivity(state)
        assertEquals(3, activity.size)
        assertEquals(
            setOf(FinanceActivityKind.PERSONAL_EXPENSE, FinanceActivityKind.GROUP_EXPENSE, FinanceActivityKind.GROUP_SETTLEMENT),
            activity.map { it.kind }.toSet()
        )
        assertEquals(-3_000L, activity.single { it.kind == FinanceActivityKind.GROUP_EXPENSE }.signedAmountMinor)
    }

    @Test fun `borrowed principal changes cash but not net position and repayment interest is separated`() {
        val loan = Loan("loan", "Bank", LoanDirection.BORROWED, 5_000, "Bank", 1)
        val state = FinanceState(
            loans = listOf(loan),
            loanPayments = listOf(LoanPayment("payment", loan.id, 1_100, 1_000, 100, "Bank", 2))
        )

        assertEquals(3_900L, overallBalance(state))
        assertEquals(4_000L, totalLoanLiabilities(state))
        assertEquals(-100L, netPosition(state))
        assertEquals(3_900L, accountBalances(state)["Bank"])
    }

    @Test fun `a transfer shows the moved amount but adds nothing`() {
        val state = FinanceState(transfers = listOf(AccountTransfer("t1", 5_000, "bank", "cash", 20_000)))
        val row = financeActivity(state).single { it.transferId == "t1" }
        assertEquals(0L, row.signedAmountMinor)
        assertEquals(5_000L, row.movedAmountMinor)
    }

    @Test fun `borrowed cash raises overall but leaves personal until interest accrues`() {
        val start = LocalDate.of(2026, 1, 1)
        val loan = Loan(
            id = "loan", counterparty = "Bank", direction = LoanDirection.BORROWED,
            principalMinor = 50_000, account = "Bank", startEpochDay = start.toEpochDay(),
            annualInterestBps = 1_200
        )
        val state = FinanceState(loans = listOf(loan))

        assertEquals(50_000L, overallBalance(state))
        assertEquals(0L, personalNetWorth(state, start))
        assertTrue(personalNetWorth(state, start.plusDays(30)) < 0L)
    }

    /** Spending borrowed cash must not count the debt twice. */
    @Test fun `spending borrowed cash counts the debt once`() {
        val start = LocalDate.of(2026, 1, 1)
        val loan = Loan(
            id = "loan", counterparty = "Friend", direction = LoanDirection.BORROWED,
            principalMinor = 50_000, account = "Bank", startEpochDay = start.toEpochDay()
        )
        val food = Transaction("t", 50_000, TransactionType.EXPENSE, "Food", "Bank", start.toEpochDay())
        val state = FinanceState(loans = listOf(loan), transactions = listOf(food))

        assertEquals(0L, overallBalance(state))
        assertEquals(-50_000L, personalNetWorth(state, start))
    }

    /** Lending moves cash into a receivable and earns nothing. */
    @Test fun `lending cash leaves personal unchanged`() {
        val start = LocalDate.of(2026, 1, 1)
        val loan = Loan(
            id = "loan", counterparty = "Friend", direction = LoanDirection.LENT,
            principalMinor = 50_000, account = "Bank", startEpochDay = start.toEpochDay()
        )
        val state = FinanceState(loans = listOf(loan))

        assertEquals(-50_000L, overallBalance(state))
        assertEquals(50_000L, totalLoanReceivables(state, start))
        assertEquals(0L, personalNetWorth(state, start))
    }

    @Test fun `account transfer moves balances without changing overall balance`() {
        val state = FinanceState(
            transactions = listOf(Transaction("income", 10_000, TransactionType.INCOME, "Salary", "Bank", january.toEpochDay())),
            transfers = listOf(AccountTransfer("withdrawal", 2_500, "Bank", "Cash", january.toEpochDay(), "Withdrew cash"))
        )

        assertEquals(10_000L, overallBalance(state))
        assertEquals(7_500L, accountBalances(state)["Bank"])
        assertEquals(2_500L, accountBalances(state)["Cash"])
        assertEquals(ReportLineType.TRANSFER, reportLines(state, ReportQuery(january, january)).single { it.id.startsWith("transfer") }.type)
    }

    @Test fun `group income creates liability for receiver and entitlement for friend`() {
        val group = FriendGroup(
            "g", "Side project", listOf("You", "Friend"),
            expenses = listOf(SharedExpense("income", "Client payment", 2_000, "You", listOf("You", "Friend"), january.toEpochDay(), type = TransactionType.INCOME, category = "Freelance"))
        )
        assertEquals(-1_000L, groupBalances(group)["You"])
        assertEquals(1_000L, groupBalances(group)["Friend"])
    }
}
