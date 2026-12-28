package com.venusta.app.ledger

import com.venusta.app.data.LoanDayCount
import com.venusta.app.data.LoanPlanType
import com.venusta.app.data.LoanPurpose
import com.venusta.app.data.UnpaidInterest

/** A common kind of loan. It only fills in the form: the user can change every choice, and enters the rate from the contract. */
enum class LoanPreset(
    val label: String,
    val planType: LoanPlanType,
    val months: Int = 1,
    val purpose: LoanPurpose = LoanPurpose.CASH,
    val interest: Boolean = true,
    val dayCount: LoanDayCount = LoanDayCount.EQUAL_MONTHS,
    val unpaidInterest: UnpaidInterest = UnpaidInterest.SEPARATE,
    /** Whether the user can also be the lender. */
    val lending: Boolean = false
) {
    FRIEND("Friend or family", LoanPlanType.OPEN, interest = false, dayCount = LoanDayCount.ACTUAL_365, lending = true),
    ONE_REPAYMENT("Pay back once", LoanPlanType.ONE_TIME, interest = false, dayCount = LoanDayCount.ACTUAL_365, lending = true),
    PERSONAL("Personal loan", LoanPlanType.EMI, 36, lending = true),
    CAR("Car loan", LoanPlanType.EMI, 60, LoanPurpose.VEHICLE),
    MORTGAGE("Mortgage", LoanPlanType.EMI, 300, LoanPurpose.PROPERTY),
    CARD_DEBT("Credit card debt", LoanPlanType.MONTHLY, dayCount = LoanDayCount.ACTUAL_365, unpaidInterest = UnpaidInterest.ADDED),
    PAY_LATER("Buy now, pay later", LoanPlanType.EQUAL_PRINCIPAL, 3, LoanPurpose.PRODUCT, interest = false),
    OTHER("Other", LoanPlanType.ONE_TIME, dayCount = LoanDayCount.ACTUAL_365, lending = true)
}
