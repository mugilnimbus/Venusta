package com.venusta.app.ui.entry

import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.DEFAULT_CREDIT_CARD_ACCOUNT_ID
import com.venusta.app.data.FinanceState
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanDayCount
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanFee
import com.venusta.app.data.LoanPlanType
import com.venusta.app.data.LoanRateChange
import com.venusta.app.data.UnpaidInterest
import com.venusta.app.ledger.LoanPreset
import com.venusta.app.ledger.loanProblem
import com.venusta.app.ledger.smallestLoanPayment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LoanFormTest {
    private fun form(existing: Loan? = null) = LoanForm(EntryDraftStore().open(EntryDraftKey("loan", existing?.id)), FinanceState(), existing)

    @Test fun `each kind of loan needs only the amount, the lender and the rate`() {
        LoanPreset.entries.forEach { preset ->
            val form = form()
            form.choose(preset)
            form.principal = "10000"; form.terms = form.terms.copy(counterparty = "Asha")
            if (form.rate.isEmpty()) { assertNull("$preset must not guess the rate", form.loan()); form.rate = "6" }
            if (preset == LoanPreset.CARD_DEBT) form.monthlyPayment = "500"
            val loan = form.loan()!!
            assertNull("$preset: ${loanProblem(loan)}", loanProblem(loan))
            assertNull(smallestLoanPayment(loan))
            assertEquals(preset.planType, loan.planType)
        }
    }

    @Test fun `card debt starts on the card, and its months follow from the payment`() {
        val form = form()
        form.choose(LoanPreset.CARD_DEBT)
        assertEquals(DEFAULT_CREDIT_CARD_ACCOUNT_ID, form.terms.account)
        form.principal = "2000"; form.rate = "20"; form.monthlyPayment = "100"
        assertEquals(25, form.loan()!!.termMonths)
        form.choose(LoanPreset.PERSONAL)
        assertEquals("another kind leaves the card", DEFAULT_BANK_ACCOUNT_ID, form.terms.account)
        assertEquals("the money is not on the card", 0L, form.loan()?.monthlyPaymentMinor ?: 0L)
    }

    @Test fun `opening and saving a loan changes nothing`() {
        val loan = Loan(
            "l", "Bank", LoanDirection.BORROWED, 1_000_000, DEFAULT_BANK_ACCOUNT_ID, 20_500, planType = LoanPlanType.BALLOON, annualInterestBps = 600, termMonths = 12,
            dueDay = java.time.LocalDate.ofEpochDay(20_531).dayOfMonth, firstDueEpochDay = 20_531, balloonMinor = 400_000, dayCount = LoanDayCount.ACTUAL_360, unpaidInterest = UnpaidInterest.ADDED,
            rateChanges = listOf(LoanRateChange(20_600, 700)), fees = listOf(LoanFee("f", 20_500, 5_000)), monthlyPaymentMinor = 60_000, note = "Contract 7"
        )
        assertEquals(loan, form(loan).loan())
    }
}
