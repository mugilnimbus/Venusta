package com.venusta.app.ledger

import com.venusta.app.data.AccountLiquidity
import com.venusta.app.data.AccountNature
import com.venusta.app.data.AccountTransfer
import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.DEFAULT_CASH_ACCOUNT_ID
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.FriendGroup
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanCashTreatment
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanPayment
import com.venusta.app.data.LoanPlanType
import com.venusta.app.data.LoanPurpose
import com.venusta.app.data.ScheduledPayment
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

class FiguresTest {
    private fun figures(state: FinanceState, day: LocalDate = LocalDate.of(2026, 12, 31)) = Figures(PersonalBook(state), day)
    private val january = LocalDate.of(2025, 1, 15)
    private val today = LocalDate.of(2026, 8, 16)
    private val day = LocalDate.of(2026, 5, 20)
    private val bankId = "11111111-1111-4111-8111-111111111111"
    private val euro = FinancialAccount("eur", "Irish bank", FinancialAccountType.BANK, openingBalanceMinor = 100_000)
    /** 1,000.00 euro, 5,000.00 rupees, and 1,000.00 rupees still owed for a scooter. */
    private val abroad = FinanceState(
        currencyCode = "EUR", financialAccounts = listOf(euro, FinancialAccount("inr", "Indian bank", FinancialAccountType.BANK, openingBalanceMinor = 500_000, currencyCode = "INR")),
        loans = listOf(Loan("l", "Dealer", LoanDirection.BORROWED, 100_000, "inr", day.toEpochDay(), purpose = LoanPurpose.VEHICLE, initialCashImpactMinor = 0, initialAccountChangeMinor = 0))
    )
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
        reconciledBalanceMinor = reconciledMinor, reconciledEpochDay = reconciledMinor?.let { today.toEpochDay() }
    )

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
        val reports = reportLines(PersonalBook(state), ReportQuery(day, day))

        assertEquals(6_500L, reports.sumOf { it.spendingImpactMinor })
        assertEquals(10_000L, figures(state, day).accountOut)
        assertEquals(2_000L, figures(state).available)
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

        assertEquals(-2_500L, figures(state).run { groupsOweUser - groupDebt })
        assertEquals(8_000L, figures(state).available)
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

        assertEquals(7_000L, figures(state).available)
        assertEquals(750L, figures(state).run { groupsOweUser - groupDebt })
        assertEquals(7_000L, PersonalBook(state).balance("Bank", LocalDate.MAX))
    }

    @Test fun `borrowed principal changes cash but not net position and repayment interest is separated`() {
        val loan = Loan("loan", "Bank", LoanDirection.BORROWED, 5_000, "Bank", 1)
        val state = FinanceState(
            loans = listOf(loan),
            loanPayments = listOf(LoanPayment("payment", loan.id, 1_100, 1_000, 100, "Bank", 2))
        )

        assertEquals(3_900L, figures(state).available)
        assertEquals(4_000L, figures(state).loanDebt)
        assertEquals(-100L, figures(state).netWorth)
        assertEquals(3_900L, PersonalBook(state).balance("Bank", LocalDate.MAX))
    }

    @Test fun `borrowed cash raises overall but leaves personal until interest accrues`() {
        val start = LocalDate.of(2026, 1, 1)
        val loan = Loan(
            id = "loan", counterparty = "Bank", direction = LoanDirection.BORROWED,
            principalMinor = 50_000, account = "Bank", startEpochDay = start.toEpochDay(),
            annualInterestBps = 1_200
        )
        val state = FinanceState(loans = listOf(loan))

        assertEquals(50_000L, figures(state).available)
        assertEquals(0L, figures(state, start).netWorth)
        assertTrue(figures(state, start.plusDays(30)).netWorth < 0L)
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

        assertEquals(0L, figures(state).available)
        assertEquals(-50_000L, figures(state, start).netWorth)
    }

    /** Lending moves cash into a receivable and earns nothing. */
    @Test fun `lending cash leaves personal unchanged`() {
        val start = LocalDate.of(2026, 1, 1)
        val loan = Loan(
            id = "loan", counterparty = "Friend", direction = LoanDirection.LENT,
            principalMinor = 50_000, account = "Bank", startEpochDay = start.toEpochDay()
        )
        val state = FinanceState(loans = listOf(loan))

        assertEquals(-50_000L, figures(state).available)
        assertEquals(50_000L, figures(state, start).loansOwedToUser)
        assertEquals(0L, figures(state, start).netWorth)
    }

    @Test fun `account transfer moves balances without changing overall balance`() {
        val state = FinanceState(
            transactions = listOf(Transaction("income", 10_000, TransactionType.INCOME, "Salary", "Bank", january.toEpochDay())),
            transfers = listOf(AccountTransfer("withdrawal", 2_500, "Bank", "Cash", january.toEpochDay(), "Withdrew cash"))
        )

        assertEquals(10_000L, figures(state).available)
        assertEquals(7_500L, PersonalBook(state).balance("Bank", LocalDate.MAX))
        assertEquals(2_500L, PersonalBook(state).balance("Cash", LocalDate.MAX))
        assertEquals(ReportLineType.TRANSFER, reportLines(PersonalBook(state), ReportQuery(january, january)).single { it.id.startsWith("transfer") }.type)
    }

    @Test fun `opening balances and credit cards produce cash and net worth separately`() {
        val day = LocalDate.of(2026, 8, 24).toEpochDay()
        val cardId = "33333333-3333-4333-8333-333333333333"
        val state = FinanceState(
            financialAccounts = listOf(
                FinancialAccount(bankId, "Current", FinancialAccountType.BANK, openingBalanceMinor = 100_000, openingEpochDay = day),
                FinancialAccount(cardId, "Card", FinancialAccountType.CREDIT_CARD, openingBalanceMinor = 20_000, openingEpochDay = day, nature = AccountNature.LIABILITY, liquidity = AccountLiquidity.NON_LIQUID)
            ),
            transactions = listOf(
                Transaction("bank-spend", 10_000, TransactionType.EXPENSE, "Food", bankId, day),
                Transaction("card-spend", 5_000, TransactionType.EXPENSE, "Travel", cardId, day),
                Transaction("old", 50_000, TransactionType.INCOME, "Old history", bankId, day - 1)
            ),
            transfers = listOf(AccountTransfer("card-payment", 5_000, bankId, cardId, day))
        )

        assertEquals(85_000L, PersonalBook(state).balance(bankId, LocalDate.ofEpochDay(day)))
        assertEquals(20_000L, PersonalBook(state).balance(cardId, LocalDate.ofEpochDay(day)))
        assertEquals(85_000L, figures(state).available)
        assertEquals(65_000L, figures(state, LocalDate.ofEpochDay(day)).netWorth)
        assertEquals(65_000L, figures(state, LocalDate.ofEpochDay(day)).netWorth)
    }

    @Test fun `financed purchase adds debt but never principal cash`() {
        val start = LocalDate.of(2026, 8, 1)
        val loan = Loan(
            id = "loan", counterparty = "Car lender", direction = LoanDirection.BORROWED,
            principalMinor = 1_000_000, account = bankId, startEpochDay = start.toEpochDay(),
            cashTreatment = LoanCashTreatment.FULL_HISTORY, initialCashImpactMinor = 0,
            purpose = LoanPurpose.VEHICLE, downPaymentMinor = 200_000,
            initialAccountChangeMinor = -200_000
        )
        val state = FinanceState(
            financialAccounts = listOf(FinancialAccount(bankId, "AIB current", FinancialAccountType.BANK)),
            loans = listOf(loan)
        )

        assertEquals(-200_000L, PersonalBook(state).balance(bankId, LocalDate.MAX))
        assertEquals(-200_000L, figures(state).available)
        assertEquals(1_000_000L, figures(state, start).loanDebt)
        assertEquals(-1_200_000L, figures(state, start).netWorth)
    }

    @Test fun `cycle cash requirement separates paid cash from remaining commitments`() {
        val today = LocalDate.of(2026, 8, 10)
        val loan = Loan(
            id = "loan", counterparty = "Bank", direction = LoanDirection.BORROWED,
            principalMinor = 40_000, account = DEFAULT_BANK_ACCOUNT_ID,
            startEpochDay = LocalDate.of(2026, 7, 1).toEpochDay(),
            planType = LoanPlanType.MONTHLY, termMonths = 1, monthlyPaymentMinor = 10_000,
            firstDueEpochDay = LocalDate.of(2026, 8, 15).toEpochDay()
        )
        val schedule = ScheduledPayment(
            id = "subscription", title = "Software", amountMinor = 2_300,
            category = "Bills", account = DEFAULT_BANK_ACCOUNT_ID,
            startEpochDay = LocalDate.of(2026, 8, 12).toEpochDay()
        )
        val group = FriendGroup(
            id = "group", name = "Home", members = listOf("You", "Friend"),
            expenses = listOf(
                SharedExpense(
                    id = "shared", title = "Dinner", amountMinor = 4_000,
                    paidBy = "Friend", participants = listOf("You", "Friend"),
                    epochDay = today.toEpochDay()
                )
            )
        )
        val state = FinanceState(
            transactions = listOf(
                Transaction("expense", 5_000, TransactionType.EXPENSE, "Food", DEFAULT_BANK_ACCOUNT_ID, today.toEpochDay())
            ),
            transfers = listOf(
                AccountTransfer("move", 2_000, DEFAULT_BANK_ACCOUNT_ID, DEFAULT_CASH_ACCOUNT_ID, today.toEpochDay())
            ),
            loans = listOf(loan), scheduledPayments = listOf(schedule), groups = listOf(group)
        )

        val requirement = figures(state, today).cashRequirement

        assertEquals(5_000L, requirement.paidSoFarMinor)
        assertEquals(10_000L, requirement.loanPaymentsDueMinor)
        assertEquals(2_300L, requirement.scheduledPaymentsDueMinor)
        assertEquals(2_000L, requirement.groupAmountsOwedMinor)
        assertEquals(14_300L, requirement.stillDueMinor)
        assertEquals(19_300L, requirement.expectedOutgoMinor)
        assertEquals(20_700L, requirement.availableAfterCommitmentsMinor)
        assertEquals(3, requirement.dueOccurrenceCount)
    }

    @Test fun `paid schedule moves from still due to paid without double counting`() {
        val due = LocalDate.of(2026, 8, 12)
        val schedule = ScheduledPayment(
            id = "subscription", title = "Software", amountMinor = 2_300,
            category = "Bills", account = DEFAULT_BANK_ACCOUNT_ID,
            startEpochDay = due.toEpochDay(), completedDueEpochDays = listOf(due.toEpochDay()),
            lastCompletedDueEpochDay = due.toEpochDay()
        )
        val paid = Transaction(
            id = "paid", amountMinor = 2_300, type = TransactionType.EXPENSE,
            category = "Bills", account = DEFAULT_BANK_ACCOUNT_ID, epochDay = due.toEpochDay(),
            scheduledPaymentId = schedule.id, scheduledDueEpochDay = due.toEpochDay()
        )
        val completed = figures(FinanceState(transactions = listOf(paid), scheduledPayments = listOf(schedule)), due).cashRequirement
        assertEquals(2_300L, completed.paidSoFarMinor)
        assertEquals(0L, completed.stillDueMinor)
        assertEquals(2_300L, completed.expectedOutgoMinor)

        val reopened = figures(FinanceState(scheduledPayments = listOf(reopenScheduledOccurrence(schedule, due.toEpochDay()))), due).cashRequirement
        assertEquals(0L, reopened.paidSoFarMinor)
        assertEquals(2_300L, reopened.stillDueMinor)
        assertEquals(2_300L, reopened.expectedOutgoMinor)
    }

    @Test fun `full loan instalment is cash required while only interest is spent`() {
        val due = LocalDate.of(2026, 8, 10)
        val loan = Loan(
            id = "loan", counterparty = "Bank", direction = LoanDirection.BORROWED,
            principalMinor = 50_000, account = DEFAULT_BANK_ACCOUNT_ID,
            startEpochDay = LocalDate.of(2026, 7, 1).toEpochDay(),
            planType = LoanPlanType.MONTHLY, termMonths = 1, monthlyPaymentMinor = 11_000,
            firstDueEpochDay = due.toEpochDay(), initialCashImpactMinor = 0,
            initialAccountChangeMinor = 0
        )
        val payment = LoanPayment(
            id = "payment", loanId = loan.id, amountMinor = 11_000,
            principalMinor = 10_000, interestMinor = 1_000, account = DEFAULT_BANK_ACCOUNT_ID,
            epochDay = due.toEpochDay(), scheduledDueEpochDay = due.toEpochDay()
        )
        val state = FinanceState(loans = listOf(loan), loanPayments = listOf(payment))
        val requirement = figures(state, due).cashRequirement
        val cycle = monthlyCycle(due, state.monthStartDay)
        val spent = reportLines(PersonalBook(state), ReportQuery(cycle.start, due)).sumOf { it.spendingImpactMinor }

        assertEquals(11_000L, requirement.paidSoFarMinor)
        assertEquals(11_000L, requirement.expectedOutgoMinor)
        assertEquals(1_000L, spent)
    }

    @Test fun `full history reconstructs disbursement and past cash payments`() {
        val loan = oldEmi(LoanCashTreatment.FULL_HISTORY, cashMinor = 400_000, reconciledMinor = null)
        val payments = historicalLoanPayments(loan, 18, today)
        val state = FinanceState(loans = listOf(loan), loanPayments = payments)

        assertTrue(payments.all { it.affectsCashBalance })
        assertEquals(400_000 - payments.sumOf { it.amountMinor }, figures(state).available)
    }

    @Test fun `current remainder adds only cash still available`() {
        val loan = oldEmi(LoanCashTreatment.CURRENT_REMAINDER, cashMinor = 20_000)
        val state = FinanceState(loans = listOf(loan), loanPayments = historicalLoanPayments(loan, 18, today))

        assertEquals(20_000, figures(state).available)
        assertEquals(20_000L, PersonalBook(state).balance("Bank", LocalDate.MAX))
        assertEquals(93_017, figures(state, today).loanDebt)
    }

    @Test fun `money and debt in another currency have figures of their own`() {
        val book = PersonalBook(abroad)
        val home = Figures(book, day)
        val rupees = Figures(book, day, "INR")
        assertEquals(listOf(100_000L, 0L, 100_000L), listOf(home.available, home.loanDebt, home.netWorth))
        assertEquals(listOf(500_000L, 100_000L, 400_000L), listOf(rupees.available, rupees.loanDebt, rupees.netWorth))
    }

    @Test fun `each currency needs money only for its own payments`() {
        val state = abroad.copy(
            transactions = listOf(Transaction("t", 30_000, TransactionType.EXPENSE, "Food", "inr", day.toEpochDay())),
            scheduledPayments = listOf(ScheduledPayment("s", "Rent", 20_000, "Housing", "inr", day.plusDays(2).toEpochDay()))
        )
        val book = PersonalBook(state)
        assertEquals(0L to 0L, Figures(book, day).cashRequirement.let { it.paidSoFarMinor to it.scheduledPaymentsDueMinor })
        assertEquals(30_000L to 20_000L, Figures(book, day, "INR").cashRequirement.let { it.paidSoFarMinor to it.scheduledPaymentsDueMinor })
    }

    @Test fun `a repayment dated tomorrow changes the money and the debt tomorrow`() {
        val loan = Loan("l", "Sam", LoanDirection.BORROWED, 10_000, "eur", day.toEpochDay())
        val state = FinanceState(financialAccounts = listOf(euro), loans = listOf(loan), loanPayments = listOf(LoanPayment("p", "l", 4_000, 4_000, 0, "eur", day.plusDays(1).toEpochDay())))
        assertEquals(110_000L to 10_000L, figures(state, day).let { it.available to it.loanDebt })
        assertEquals(106_000L to 6_000L, figures(state, day.plusDays(1)).let { it.available to it.loanDebt })
    }
}
