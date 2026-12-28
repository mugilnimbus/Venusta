package com.venusta.app.ledger

import com.venusta.app.data.AccountTransfer
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.FriendGroup
import com.venusta.app.data.Investment
import com.venusta.app.data.InvestmentEntry
import com.venusta.app.data.InvestmentEntryType
import com.venusta.app.data.InvestmentKind
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanFee
import com.venusta.app.data.LoanPayment
import com.venusta.app.data.Settlement
import com.venusta.app.data.SharedExpense
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionType
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The page of one entry: the right amount, the right facts, and a request only when something is missing. */
class ActivityDetailsTest {
    private val today = LocalDate.of(2026, 8, 18)
    private val abroad = FinanceState(currencyCode = "EUR", financialAccounts = listOf(
        FinancialAccount("eur", "Irish bank", FinancialAccountType.BANK), FinancialAccount("inr", "Indian bank", FinancialAccountType.BANK, currencyCode = "INR")
    ))

    private fun details(state: FinanceState, pick: (FinanceActivity) -> Boolean = { true }) =
        PersonalBook(state).let { book -> activityDetails(financeActivity(book).single(pick), book, today) }
    private fun ActivityDetails.fact(label: String) = groups.flatMap { it.facts }.firstOrNull { it.label == label }?.value
    private fun ActivityDetails.amount() = Triple(amountMinor, currencyCode, signed)

    @Test fun `an expense shows what left the account`() {
        val shown = details(FinanceState(transactions = listOf(Transaction("t", 200, TransactionType.EXPENSE, "Fun", "Bank", today.toEpochDay()))))
        assertEquals(Triple(-200L, "EUR", true), shown.amount())
        assertEquals("Fun", shown.fact("Category"))
        assertEquals("Bank", shown.fact("Account"))
        assertNull(shown.attention)
    }

    @Test fun `an expense abroad is shown in the currency of its account`() {
        val shown = details(abroad.copy(transactions = listOf(Transaction("t", 50_000, TransactionType.EXPENSE, "Food", "inr", today.toEpochDay()))))
        assertEquals(Triple(-50_000L, "INR", true), shown.amount())
    }

    @Test fun `a transfer between currencies shows what arrived and its rate`() {
        val shown = details(abroad.copy(transfers = listOf(AccountTransfer("t", 100_000, "eur", "inr", today.toEpochDay(), receivedMinor = 9_025_000))))
        assertEquals(Triple(100_000L, "EUR", false), shown.amount())
        assertEquals(money(9_025_000, "INR"), shown.fact("Received"))
        assertEquals("1 EUR = 90.25 INR", shown.fact("Exchange rate"))
    }

    @Test fun `a transfer without the received amount asks for it`() {
        val shown = details(abroad.copy(transfers = listOf(AccountTransfer("t", 100_000, "eur", "inr", today.toEpochDay()))))
        assertTrue("Indian bank" in shown.attention.orEmpty())
    }

    @Test fun `a loan shows its size, the money received and what is owed today`() {
        val loan = Loan("l", "Lender", LoanDirection.BORROWED, 1_000_000, "Bank", today.minusDays(73).toEpochDay(), annualInterestBps = 1_000, initialCashImpactMinor = 300_000)
        val shown = details(FinanceState(loans = listOf(loan)))
        assertEquals(Triple(1_000_000L, "EUR", false), shown.amount())
        assertEquals(money(300_000, "EUR"), shown.fact("Added to Bank"))
        assertEquals("Bank", details(FinanceState(loans = listOf(loan.copy(initialAccountChangeMinor = loan.principalMinor)))).fact("Added to"))
        assertEquals(money(20_000, "EUR"), shown.fact("Unpaid interest"))
        assertEquals(money(1_020_000, "EUR"), shown.fact("You owe"))
    }

    @Test fun `a fee on the loan explains why more is owed than was borrowed`() {
        val loan = Loan("l", "Lender", LoanDirection.BORROWED, 2_000_000, "Bank", today.toEpochDay(), fees = listOf(LoanFee("f", today.toEpochDay(), 10_000)))
        val shown = details(FinanceState(loans = listOf(loan)))
        assertEquals(money(10_000, "EUR"), shown.fact("Fees"))
        assertEquals(money(2_010_000, "EUR"), shown.fact("You owe"))
        assertNull(details(FinanceState(loans = listOf(loan.copy(fees = emptyList())))).fact("Fees"))
    }

    @Test fun `a loan payment shows its two parts, and an old one says that the balance did not change`() {
        val loan = Loan("l", "Lender", LoanDirection.BORROWED, 50_000, "Bank", today.toEpochDay())
        val payment = LoanPayment("p", "l", 11_000, 10_000, 1_000, "Bank", today.toEpochDay())
        fun shown(item: LoanPayment) = details(FinanceState(loans = listOf(loan), loanPayments = listOf(item))) { it.loanPaymentId == "p" }
        val paid = shown(payment)
        assertEquals(Triple(-11_000L, "EUR", true), paid.amount())
        assertEquals(money(10_000, "EUR") to money(1_000, "EUR"), paid.fact("Loan") to paid.fact("Interest"))
        assertEquals(money(40_000, "EUR"), paid.fact("You owe"))
        val old = shown(payment.copy(affectsCashBalance = false))
        assertEquals(Triple(11_000L, "EUR", false), old.amount())
        assertEquals("Balance not changed", old.groups.first().facts.first { it.label == "Account" }.detail)
    }

    private fun shared(payer: String) = FinanceState(ownerName = "You", groups = listOf(FriendGroup("g", "Trip", listOf("You", "Friend"),
        expenses = listOf(SharedExpense("e", "Dinner", 3_000, payer, listOf("You", "Friend"), today.toEpochDay(), category = "Food", account = "Bank")))))

    @Test fun `a shared expense shows the user's share and what the others share`() {
        val paid = details(shared("You"))
        assertEquals(Triple(-1_500L, "EUR", true), paid.amount())
        assertEquals(money(3_000, "EUR"), paid.fact("Full amount"))
        assertEquals(money(1_500, "EUR"), paid.fact("Share of the others"))
        val owing = details(shared("Friend"))
        assertEquals(-1_500L, owing.amountMinor)
        assertEquals("Friend", owing.fact("Paid by"))
        assertNull(owing.fact("Account"))
    }

    @Test fun `a settlement between other members moves none of the user's money`() {
        val group = FriendGroup("g", "Trip", listOf("You", "A", "B"), settlements = listOf(Settlement("s", "A", "B", 700, today.toEpochDay())))
        val shown = details(FinanceState(ownerName = "You", groups = listOf(group)))
        assertEquals(Triple(700L, "EUR", false), shown.amount())
        assertNull(shown.fact("Account"))
    }

    @Test fun `an investment shows the money paid in, and company money leaves the user's accounts alone`() {
        val startup = FinanceState(investments = listOf(Investment("i", "Startup", InvestmentKind.STARTUP, startEpochDay = today.toEpochDay())))
        fun entry(type: InvestmentEntryType, account: String?) = InvestmentEntry("e", "i", type, 90_000, "Capital", personalAccountId = account, epochDay = today.toEpochDay())
        val paidIn = details(startup.copy(investmentEntries = listOf(entry(InvestmentEntryType.CONTRIBUTION, "Bank"))))
        assertEquals(Triple(-90_000L, "EUR", true), paidIn.amount())
        assertEquals(money(90_000, "EUR"), paidIn.fact("Cost"))
        val company = details(startup.copy(investmentEntries = listOf(entry(InvestmentEntryType.OPERATING_INCOME, null))))
        assertEquals(Triple(90_000L, "EUR", false), company.amount())
        assertNull(company.fact("Account"))
    }
}
