package com.venusta.app.reports

import com.venusta.app.data.AccountTransfer
import com.venusta.app.data.ExpenseSet
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.FriendGroup
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanCashTreatment
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanPayment
import com.venusta.app.data.SharedExpense
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionLineItem
import com.venusta.app.data.TransactionType
import com.venusta.app.ledger.PersonalBook
import com.venusta.app.ledger.financeActivity
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReportEngineTest {
    private val january = LocalDate.of(2025, 1, 15)
    private val february = LocalDate.of(2025, 2, 15)

    @Test fun `date and expense set filters select only matching rows`() {
        val set = ExpenseSet("set-1", "Solo trip")
        val state = FinanceState(
            expenseSets = listOf(set),
            transactions = listOf(
                Transaction("included", 1_000, TransactionType.EXPENSE, "Travel", "Cash", january.toEpochDay(), expenseSetId = set.id),
                Transaction("wrong-set", 2_000, TransactionType.EXPENSE, "Food", "Cash", january.toEpochDay()),
                Transaction("wrong-date", 3_000, TransactionType.EXPENSE, "Travel", "Cash", february.toEpochDay(), expenseSetId = set.id)
            )
        )

        val lines = reportLines(PersonalBook(state), ReportQuery(LocalDate.of(2025, 1, 1), LocalDate.of(2025, 1, 31), ReportScopeType.EXPENSE_SET, set.id))
        assertEquals(listOf("personal:included"), lines.map { it.id })
    }

    @Test fun `scoped csv contains only displayed group and escapes notes`() {
        val state = FinanceState(
            ownerName = "You",
            groups = listOf(
                FriendGroup("g1", "Holiday", listOf("You", "Friend"), expenses = listOf(SharedExpense("e1", "Dinner", 1_500, "You", listOf("You", "Friend"), january.toEpochDay(), "Nice, place", category = "Food"))),
                FriendGroup("g2", "Home", listOf("You"), expenses = listOf(SharedExpense("e2", "Bill", 5_000, "You", listOf("You"), january.toEpochDay())))
            )
        )
        val lines = reportLines(PersonalBook(state), ReportQuery(january.minusDays(1), january.plusDays(1), ReportScopeType.SHARED_GROUP, "g1"))
        val csv = reportCsv(lines)

        assertEquals(1, lines.size)
        assertTrue("Holiday" in csv && "Nice, place" in csv)
        assertFalse("Home" in csv)
    }

    @Test fun `all finance report uses users group share while group report uses full amount`() {
        val group = FriendGroup(
            "g", "Dinner", listOf("You", "Friend"),
            expenses = listOf(SharedExpense("meal", "Meal", 1_500, "You", listOf("You", "Friend"), january.toEpochDay(), category = "Food"))
        )
        val state = FinanceState(ownerName = "You", groups = listOf(group))

        assertEquals(750L, reportLines(PersonalBook(state), ReportQuery(january, january)).single().amountMinor)
        assertEquals(1_500L, reportLines(PersonalBook(state), ReportQuery(january, january, ReportScopeType.SHARED_GROUP, group.id)).single().amountMinor)
    }

    @Test fun `all finance spending adds personal expense and users shared share`() {
        val state = FinanceState(
            ownerName = "You",
            transactions = listOf(Transaction("transport", 5_000, TransactionType.EXPENSE, "Transport", "Bank", january.toEpochDay())),
            groups = listOf(FriendGroup("g", "Dinner", listOf("You", "Friend"), expenses = listOf(
                SharedExpense("meal", "Dinner", 3_000, "You", listOf("You", "Friend"), january.toEpochDay(), category = "Food")
            )))
        )

        val lines = reportLines(PersonalBook(state), ReportQuery(january, january))
        assertEquals(6_500L, lines.sumOf { it.expenseImpactMinor })
    }

    @Test fun `loan principal is neutral and only interest changes report net`() {
        val loan = Loan("loan", "Bank", LoanDirection.BORROWED, 5_000, "Bank", january.toEpochDay())
        val state = FinanceState(
            loans = listOf(loan),
            loanPayments = listOf(LoanPayment("payment", loan.id, 1_100, 1_000, 100, "Bank", january.toEpochDay()))
        )

        val lines = reportLines(PersonalBook(state), ReportQuery(january, january))
        assertEquals(0L, lines.sumOf { it.incomeImpactMinor })
        assertEquals(100L, lines.sumOf { it.expenseImpactMinor })
        assertTrue(reportCsv(lines).contains("cash_amount_minor,income_impact_minor,expense_impact_minor"))
    }

    @Test fun `cash flow includes full loan payment while economic report includes only interest`() {
        val loan = Loan("loan", "Bank", LoanDirection.BORROWED, 50_000, "Bank", january.minusDays(1).toEpochDay())
        val payment = LoanPayment("payment", loan.id, 11_035, 9_652, 1_383, "Bank", january.toEpochDay())
        val state = FinanceState(loans = listOf(loan), loanPayments = listOf(payment))

        val economic = reportLines(PersonalBook(state), ReportQuery(january, january, measure = ReportMeasure.ECONOMIC)).single()
        val cashFlow = reportLines(PersonalBook(state), ReportQuery(january, january, measure = ReportMeasure.CASH_FLOW)).single()

        assertEquals(1_383L, economic.outflowFor(ReportMeasure.ECONOMIC))
        assertEquals(11_035L, cashFlow.outflowFor(ReportMeasure.CASH_FLOW))
        assertEquals("Loan interest", economic.categoryFor(ReportMeasure.ECONOMIC))
        assertEquals("Loan repayment", cashFlow.categoryFor(ReportMeasure.CASH_FLOW))
        assertTrue(cashFlow.note.contains("Principal 96.52 • Interest 13.83"))
    }

    @Test fun `liability only loan does not invent historical cash but future payment is cash out`() {
        val loan = Loan(
            "loan", "Bank", LoanDirection.BORROWED, 50_000, "Bank", january.toEpochDay(),
            cashTreatment = LoanCashTreatment.LIABILITY_ONLY,
            initialCashImpactMinor = 0,
            initialAccountChangeMinor = 0
        )
        val historical = LoanPayment("old", loan.id, 10_000, 9_000, 1_000, "Bank", january.toEpochDay(), affectsCashBalance = false)
        val current = LoanPayment("current", loan.id, 11_000, 10_000, 1_000, "Bank", january.plusDays(1).toEpochDay())
        val state = FinanceState(loans = listOf(loan), loanPayments = listOf(historical, current))

        val lines = reportLines(PersonalBook(state), ReportQuery(january, january.plusDays(1), measure = ReportMeasure.CASH_FLOW))

        assertEquals(0L, lines.single { it.id == "loan:loan" }.cashInImpactMinor)
        assertEquals(0L, lines.single { it.id == "loan-payment:old" }.cashOutImpactMinor)
        assertEquals(11_000L, lines.single { it.id == "loan-payment:current" }.cashOutImpactMinor)
    }

    @Test fun `cash flow category filter and csv use cash columns`() {
        val loan = Loan("loan", "Bank", LoanDirection.BORROWED, 50_000, "Bank", january.minusDays(1).toEpochDay())
        val state = FinanceState(
            loans = listOf(loan),
            loanPayments = listOf(LoanPayment("payment", loan.id, 11_035, 9_652, 1_383, "Bank", january.toEpochDay()))
        )

        val lines = reportLines(PersonalBook(state), ReportQuery(january, january, category = "Loan repayment", measure = ReportMeasure.CASH_FLOW))
        val csv = reportCsv(lines)

        assertEquals(listOf("loan-payment:payment"), lines.map { it.id })
        assertTrue(csv.contains("cash_flow_category"))
        assertTrue(csv.contains("cash_in_impact_minor,cash_out_impact_minor"))
        assertTrue(csv.contains("Loan repayment"))
    }

    @Test fun `category filter applies to displayed lines and csv source`() {
        val state = FinanceState(
            transactions = listOf(
                Transaction("food", 1_200, TransactionType.EXPENSE, "Food", "Bank", january.toEpochDay(), note = "Groceries"),
                Transaction("travel", 3_400, TransactionType.EXPENSE, "Travel", "Bank", january.toEpochDay(), note = "Train")
            )
        )

        val lines = reportLines(PersonalBook(state), ReportQuery(january, january, category = "food"))
        val csv = reportCsv(lines)

        assertEquals(listOf("personal:food"), lines.map { it.id })
        assertTrue("Groceries" in csv)
        assertFalse("Train" in csv)
    }

    @Test fun `itemized payment moves cash once but allocates every category`() {
        val day = LocalDate.of(2026, 8, 25)
        val transaction = Transaction(
            "invoice", 1_760, TransactionType.EXPENSE, "Mixed", "Bank", day.toEpochDay(), "Test market",
            lineItems = listOf(
                TransactionLineItem("11111111-1111-4111-8111-111111111111", "Milk and bread", 420, "Food"),
                TransactionLineItem("22222222-2222-4222-8222-222222222222", "Bus ticket", 350, "Transport"),
                TransactionLineItem("33333333-3333-4333-8333-333333333333", "Cable and tax", 990, "Shopping")
            )
        )
        val state = FinanceState(transactions = listOf(transaction))
        val lines = reportLines(PersonalBook(state), ReportQuery(day, day))

        assertEquals(-1_760L, PersonalBook(state).balance("Bank", LocalDate.MAX))
        assertEquals(1_760L, lines.sumOf { it.expenseImpactMinor })
        assertEquals(mapOf("Food" to 420L, "Transport" to 350L, "Shopping" to 990L), lines.associate { it.category to it.expenseImpactMinor })
        assertEquals(1, financeActivity(PersonalBook(state)).size)
    }

    @Test fun `an entry the user paid only for others is a payment and not spending`() {
        val state = FinanceState(ownerName = "You", groups = listOf(FriendGroup("g", "Trip", listOf("You", "Friend"),
            expenses = listOf(SharedExpense("taxi", "Taxi", 2_000, "You", listOf("Friend"), january.toEpochDay(), category = "Travel")))))
        val line = reportLines(PersonalBook(state), ReportQuery(january, january)).single()
        assertEquals(listOf(2_000L, 0L, 2_000L), listOf(line.amountMinor, line.expenseImpactMinor, line.cashOutImpactMinor))
    }

    private val abroad = FinanceState(
        currencyCode = "EUR", ownerName = "You",
        financialAccounts = listOf(FinancialAccount("eur", "Irish bank", FinancialAccountType.BANK), FinancialAccount("inr", "Indian bank", FinancialAccountType.BANK, currencyCode = "INR"))
    )

    @Test fun `spending abroad is reported in the currency of the account`() {
        val line = reportLines(PersonalBook(abroad.copy(transactions = listOf(Transaction("t", 50_000, TransactionType.EXPENSE, "Food", "inr", january.toEpochDay())))), ReportQuery(january, january)).single()
        assertEquals("INR", line.currencyCode)
        assertEquals(listOf(50_000L, 50_000L, 50_000L), listOf(line.amountMinor, line.spendingImpactMinor, line.cashOutImpactMinor))
    }

    @Test fun `a transfer between currencies leaves one and arrives in the other`() {
        val state = abroad.copy(transfers = listOf(AccountTransfer("t", 100_000, "eur", "inr", january.toEpochDay(), receivedMinor = 9_025_000)))
        val lines = reportLines(PersonalBook(state), ReportQuery(january, january)).associateBy { it.currencyCode }
        assertEquals(100_000L to 0L, lines.getValue("EUR").let { it.cashOutImpactMinor to it.cashInImpactMinor })
        assertEquals(0L to 9_025_000L, lines.getValue("INR").let { it.cashOutImpactMinor to it.cashInImpactMinor })
        assertEquals("it is not income or spending", 0L, lines.values.sumOf { it.incomeImpactMinor + it.expenseImpactMinor })
    }

    @Test fun `a shared expense paid from a rupee account is euro spending and rupee money out`() {
        val state = abroad.copy(groups = listOf(FriendGroup("g", "Trip", listOf("You", "Friend"),
            expenses = listOf(SharedExpense("e", "Dinner", 2_000, "You", listOf("You", "Friend"), january.toEpochDay(), account = "inr", accountAmountMinor = 180_500)))))
        val lines = reportLines(PersonalBook(state), ReportQuery(january, january)).associateBy { it.currencyCode }
        assertEquals(1_000L to 0L, lines.getValue("EUR").let { it.spendingImpactMinor to it.cashOutImpactMinor })
        assertEquals(0L to 180_500L, lines.getValue("INR").let { it.spendingImpactMinor to it.cashOutImpactMinor })
    }
}
