package com.venusta.app.edits

import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanCashTreatment
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanEntryKind
import com.venusta.app.data.LoanPayment
import com.venusta.app.data.LoanPaymentOrigin
import com.venusta.app.data.LoanPlanType
import com.venusta.app.data.LoanPurpose
import com.venusta.app.ledger.LoanStanding
import com.venusta.app.ledger.loanStanding
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LoanEditsTest {
    private val start = LocalDate.of(2026, 1, 10)
    private val ledger = MemoryLedger()
    private val loans = LoanEdits(ledger)

    private fun save(
        id: String? = "loan", principal: Long = 100_000, direction: LoanDirection = LoanDirection.BORROWED, treatment: LoanCashTreatment = LoanCashTreatment.FULL_HISTORY,
        purpose: LoanPurpose = LoanPurpose.CASH, available: Long = principal, down: Long = 0, paid: Int = 0
    ) = loans.saveLoan(
        id, Loan(
            "new", "Asha", direction, principal, DEFAULT_BANK_ACCOUNT_ID, start.toEpochDay(), LoanPlanType.MONTHLY, 0, termMonths = 10, dueDay = 10, monthlyPaymentMinor = principal / 10,
            firstDueEpochDay = start.plusMonths(1).toEpochDay(), cashTreatment = treatment, purpose = purpose, downPaymentMinor = down
        ), paidInstallments = paid, availableCashMinor = available
    )
    private fun pay(amount: Long, principal: Long, id: String? = null, date: LocalDate = start.plusMonths(1)) =
        loans.saveLoanPayment("loan", id, amount, principal, amount - principal, DEFAULT_BANK_ACCOUNT_ID, date, "")
    private val accountChange get() = ledger.state.loans.single().initialAccountChangeMinor

    @Test fun `borrowed money comes in and lent money goes out`() {
        save(); assertEquals(100_000L, accountChange)
        save(direction = LoanDirection.LENT); assertEquals(-100_000L, accountChange)
    }

    @Test fun `only the cash that is still there reaches the account`() {
        save(treatment = LoanCashTreatment.LIABILITY_ONLY); assertEquals(0L, accountChange)
        save(treatment = LoanCashTreatment.CURRENT_REMAINDER, available = 30_000); assertEquals(30_000L, accountChange)
    }

    @Test fun `a financed purchase takes only the down payment from the account`() {
        save(purpose = LoanPurpose.VEHICLE, down = 20_000)
        assertEquals(-20_000L, accountChange)
    }

    @Test fun `instalments paid before the loan was entered are added with it`() {
        save(id = null, paid = 3)
        val payments = ledger.state.loanPayments
        assertEquals(30_000L, payments.sumOf { it.principalMinor })
        assertTrue(payments.all { it.origin == LoanPaymentOrigin.HISTORICAL_RECONCILIATION })
        assertEquals(listOf("UPSERT LOAN") + List(3) { "UPSERT LOAN_PAYMENT" }, ledger.synced)
    }

    @Test fun `a loan is never smaller than what was already repaid`() {
        save(); pay(40_000, 40_000)
        save(principal = 30_000)
        assertEquals(100_000L, ledger.state.loans.single().principalMinor)
    }

    @Test fun `a payment never repays more than is owed`() {
        save()
        pay(110_000, 110_000)
        assertTrue(ledger.state.loanPayments.isEmpty())
        pay(110_000, 100_000, "p")
        assertEquals(10_000L, ledger.state.loanPayments.single().interestMinor)
        pay(100_000, 100_000, "p")
        assertEquals("the replaced payment does not count as owed", 100_000L, ledger.state.loanPayments.single().amountMinor)
    }

    @Test fun `a payment before the loan started is refused`() {
        save(); pay(1_000, 1_000, date = start.minusDays(1))
        assertTrue(ledger.state.loanPayments.isEmpty())
    }

    @Test fun `deleting a loan deletes its payments`() {
        save(); pay(10_000, 10_000)
        loans.deleteLoan("loan")
        assertTrue(ledger.state.loans.isEmpty() && ledger.state.loanPayments.isEmpty())
        assertEquals(listOf("DELETE LOAN", "DELETE LOAN_PAYMENT"), ledger.synced.takeLast(2))
    }

    @Test fun `a payment from an account in another currency needs the amount that left it`() {
        save()
        ledger.state = ledger.state.copy(financialAccounts = ledger.state.financialAccounts + FinancialAccount("inr", "Indian bank", FinancialAccountType.BANK, currencyCode = "INR"))
        fun payFromIndia(real: Long?) = loans.saveLoanPayment("loan", "p", 10_000, 10_000, 0, "inr", start.plusMonths(1), "", accountAmountMinor = real)
        payFromIndia(null)
        assertTrue(ledger.state.loanPayments.isEmpty())
        payFromIndia(902_500)
        assertEquals(902_500L, ledger.state.loanPayments.single().accountAmountMinor)
    }

    private fun friend(amount: Long, direction: LoanDirection, person: String = "Ben") =
        loans.saveLoan(terms = Loan("new", person, direction, amount, DEFAULT_BANK_ACCOUNT_ID, start.toEpochDay(), planType = LoanPlanType.OPEN))

    @Test fun `all money with one friend goes on one account`() {
        friend(5_000, LoanDirection.LENT); friend(3_000, LoanDirection.LENT, " ben "); friend(6_000, LoanDirection.BORROWED)
        val account = ledger.state.loans.single()
        assertEquals(listOf(LoanEntryKind.REPAYMENT, LoanEntryKind.ADVANCE), ledger.state.loanPayments.map { it.kind })
        assertEquals(LoanStanding(2_000, LoanDirection.LENT), loanStanding(account, ledger.state))
        friend(2_500, LoanDirection.BORROWED)
        assertEquals("the friend paid back too much", LoanStanding(500, LoanDirection.BORROWED), loanStanding(account, ledger.state))
        friend(1_000, LoanDirection.LENT, "Cara")
        assertEquals(2, ledger.state.loans.size)
    }

    @Test fun `a formal loan from the same friend keeps its own account`() {
        friend(5_000, LoanDirection.BORROWED, "Asha"); save()
        assertEquals(2, ledger.state.loans.size)
        assertTrue(ledger.state.loanPayments.isEmpty())
    }

    @Test fun `renaming a friend to another friend is refused`() {
        friend(5_000, LoanDirection.LENT); friend(1_000, LoanDirection.LENT, "Cara")
        val cara = ledger.state.loans.first { it.counterparty == "Cara" }
        loans.saveLoan(cara.id, cara.copy(counterparty = "Ben"))
        assertEquals(setOf("Ben", "Cara"), ledger.state.loans.map { it.counterparty }.toSet())
    }

    @Test fun `a payment below the interest is refused`() {
        fun card(payment: Long) = loans.saveLoan(terms = Loan(
            "new", "Bank", LoanDirection.BORROWED, 200_000, DEFAULT_BANK_ACCOUNT_ID, start.toEpochDay(), LoanPlanType.MONTHLY, 2_000, termMonths = 25, monthlyPaymentMinor = payment
        ))
        card(3_000); assertTrue(ledger.state.loans.isEmpty())
        card(10_000); assertEquals(1, ledger.state.loans.size)
    }

    @Test fun `editing an old instalment keeps that it moved no cash`() {
        save(id = "loan", treatment = LoanCashTreatment.LIABILITY_ONLY)
        ledger.state = ledger.state.copy(loanPayments = listOf(LoanPayment("old", "loan", 10_000, 10_000, 0, DEFAULT_BANK_ACCOUNT_ID, start.plusMonths(1).toEpochDay(), affectsCashBalance = false, origin = LoanPaymentOrigin.HISTORICAL_RECONCILIATION)))
        pay(9_000, 9_000, "old")
        val payment = ledger.state.loanPayments.single()
        assertEquals(9_000L, payment.amountMinor)
        assertFalse(payment.affectsCashBalance)
    }
}
