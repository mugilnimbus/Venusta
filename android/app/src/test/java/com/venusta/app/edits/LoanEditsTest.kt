package com.venusta.app.edits

import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.LoanCashTreatment
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanPaymentOrigin
import com.venusta.app.data.LoanPlanType
import com.venusta.app.data.LoanPurpose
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
        id, "Asha", direction, principal, DEFAULT_BANK_ACCOUNT_ID, start, LoanPlanType.MONTHLY, 0, 10, 10, principal / 10, "", start.plusMonths(1), 1, emptyList(),
        paidInstallments = paid, cashTreatment = treatment, currentlyAvailableCashMinor = available, purpose = purpose, downPaymentMinor = down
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

    @Test fun `the name of a deleted loan cannot be changed`() {
        save()
        val loan = ledger.state.loans.single()
        assertTrue(loans.saveDetails(loan.copy(counterparty = "Asha K")))
        assertEquals("Asha K", ledger.state.loans.single().counterparty)
        loans.deleteLoan("loan")
        assertFalse(loans.saveDetails(loan))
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
}
