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
import com.venusta.app.data.TransactionType
import com.venusta.app.integration.LedgerWithEverything
import com.venusta.app.ledger.PersonalBook
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReportEngineTest {
    private val january = LocalDate.of(2025, 1, 15)
    private val february = LocalDate.of(2025, 2, 15)

    @Test fun `a report has every kind of record, and each only in its own period`() {
        val book = PersonalBook(LedgerWithEverything.ledger)
        val start = LocalDate.of(2020, 1, 1)
        val end = LocalDate.of(2030, 1, 1)
        val all = reportLines(book, ReportQuery(start, end))
        assertEquals(ReportLineType.entries.toSet(), all.map { it.type }.toSet())
        for (day in all.map { it.date }.distinct()) assertEquals(all.filter { it.date == day }.map { it.id }.toSet(), reportLines(book, ReportQuery(day, day)).map { it.id }.toSet())
        assertEquals(emptyList<ReportLine>(), reportLines(book, ReportQuery(start, start)))
    }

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

    private val card = FinancialAccount("card", "Visa", FinancialAccountType.CREDIT_CARD)
    private val threeAccounts = FinanceState(currencyCode = "EUR", financialAccounts = listOf(
        FinancialAccount("bank", "Bank", FinancialAccountType.BANK), FinancialAccount("savings", "Savings", FinancialAccountType.SAVINGS), card
    ))
    private fun cashOf(state: FinanceState, vararg accounts: String) =
        reportLines(PersonalBook(state), ReportQuery(january, january, measure = ReportMeasure.CASH_FLOW, accountIds = accounts.toSet()))
            .let { lines -> lines.sumOf { it.cashInImpactMinor } to lines.sumOf { it.cashOutImpactMinor } }

    @Test fun `a transfer is money out of a chosen account and nothing when both accounts are chosen`() {
        val state = threeAccounts.copy(transfers = listOf(AccountTransfer("t", 10_000, "bank", "savings", january.toEpochDay())))
        assertEquals(0L to 0L, cashOf(state))
        assertEquals(0L to 10_000L, cashOf(state, "bank"))
        assertEquals(10_000L to 0L, cashOf(state, "savings"))
        assertEquals(0L to 0L, cashOf(state, "bank", "savings"))
        assertEquals(emptyList<ReportLine>(), reportLines(PersonalBook(state), ReportQuery(january, january, accountIds = setOf("card"))))
    }

    @Test fun `a chosen credit card shows its purchases as money out and its payment as money in`() {
        val state = threeAccounts.copy(
            transactions = listOf(Transaction("t", 5_000, TransactionType.EXPENSE, "Food", "card", january.toEpochDay())),
            transfers = listOf(AccountTransfer("pay", 3_000, "bank", "card", january.toEpochDay()))
        )
        assertEquals(3_000L to 5_000L, cashOf(state, "card"))
        assertEquals("a purchase on the card is not bank money", 0L to 3_000L, cashOf(state, "bank"))
    }

    @Test fun `a chosen rupee account has only the rupee side of a transfer`() {
        val state = abroad.copy(transfers = listOf(AccountTransfer("t", 100_000, "eur", "inr", january.toEpochDay(), receivedMinor = 9_025_000)))
        val line = reportLines(PersonalBook(state), ReportQuery(january, january, accountIds = setOf("inr"))).single()
        assertEquals(Triple("INR", 9_025_000L, 0L), Triple(line.currencyCode, line.cashInImpactMinor, line.cashOutImpactMinor))
    }

    @Test fun `a group report about chosen accounts has the user's part, and nothing that a friend paid`() {
        val state = threeAccounts.copy(ownerName = "You", groups = listOf(FriendGroup("g", "Trip", listOf("You", "Friend"), expenses = listOf(
            SharedExpense("mine", "Dinner", 2_000, "You", listOf("You", "Friend"), january.toEpochDay(), account = "bank"),
            SharedExpense("theirs", "Taxi", 1_000, "Friend", listOf("You", "Friend"), january.toEpochDay(), account = "bank")
        ))))
        val line = reportLines(PersonalBook(state), ReportQuery(january, january, ReportScopeType.SHARED_GROUP, "g", accountIds = setOf("bank"))).single()
        assertEquals(Triple("group:g:mine", 1_000L, 2_000L), Triple(line.id, line.expenseImpactMinor, line.cashOutImpactMinor))
    }
}
