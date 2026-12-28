package com.venusta.app.data

import kotlinx.serialization.Serializable

@Serializable
enum class LoanDirection(val label: String) {
    BORROWED("I borrowed"),
    LENT("I lent")
}

@Serializable
enum class LoanPlanType(val label: String, val monthly: Boolean) {
    ONE_TIME("One-time repayment", false),
    CUSTOM("Custom repayments", false),
    MONTHLY("Stable monthly repayment", true),
    EMI("EMI with interest", true),
    EQUAL_PRINCIPAL("Equal principal each month", true),
    INTEREST_ONLY("Interest only, loan at the end", true),
    BALLOON("EMI with a large last payment", true),
    /** One account for everything between the user and a friend: no dates and no interest. */
    OPEN("Running account", false)
}

/** What the interest is calculated on. */
@Serializable
enum class LoanInterestBasis(val label: String) {
    REDUCING("What is still owed"),
    FLAT("The first amount (flat rate)")
}

/** How long a period is when its interest is calculated. */
@Serializable
enum class LoanDayCount(val label: String) {
    ACTUAL_365("Real days / 365"),
    ACTUAL_360("Real days / 360"),
    EQUAL_MONTHS("Equal months")
}

/** What happens on a due date with interest that was not paid. */
@Serializable
enum class UnpaidInterest(val label: String) {
    SEPARATE("Kept apart"),
    ADDED("Added to the loan")
}

/** A new rate from [epochDay]. [monthlyPaymentMinor] is the lender's new payment, or null to let Venusta calculate it. */
@Serializable
data class LoanRateChange(
    val epochDay: Long,
    val annualInterestBps: Int,
    val monthlyPaymentMinor: Long? = null
)

/** A fee of the lender. It is added to the loan, or paid from [account]. */
@Serializable
data class LoanFee(
    val id: String,
    val epochDay: Long,
    val amountMinor: Long,
    val account: String? = null
)

@Serializable
enum class LoanCashTreatment(val label: String) {
    FULL_HISTORY("Import full cash history"),
    LIABILITY_ONLY("Track remaining debt only"),
    CURRENT_REMAINDER("Add only cash still available")
}

@Serializable
enum class LoanPurpose(val label: String) {
    CASH("Cash loan"),
    VEHICLE("Vehicle finance"),
    PROPERTY("Property / mortgage"),
    PRODUCT("Product EMI"),
    EDUCATION("Education loan"),
    OTHER("Other financed purchase")
}

@Serializable
enum class LoanInterestMode(val label: String) {
    KNOWN_RATE("I know the rate"),
    DERIVED_FROM_PAYMENT("Calculate from payment"),
    VARIABLE_RATE("Variable or changing rate")
}

@Serializable
data class PlannedLoanPayment(
    val id: String,
    val dueEpochDay: Long,
    val amountMinor: Long
)

/**
 * A loan principal is a liability or receivable, never income or spending.
 * Cash moves when the loan starts and when a repayment is recorded. Only the
 * interest part of a repayment contributes to income/expense reports.
 */
@Serializable
data class Loan(
    val id: String,
    val counterparty: String,
    val direction: LoanDirection,
    val principalMinor: Long,
    val account: String,
    val startEpochDay: Long,
    val planType: LoanPlanType = LoanPlanType.ONE_TIME,
    val annualInterestBps: Int = 0,
    val interestMode: LoanInterestMode = LoanInterestMode.KNOWN_RATE,
    val termMonths: Int = 1,
    val dueDay: Int = 1,
    /** The payment that the user entered. Zero lets Venusta calculate it. */
    val monthlyPaymentMinor: Long = 0,
    val note: String = "",
    val firstDueEpochDay: Long? = null,
    val reminderDaysBefore: Int = 1,
    val customRepayments: List<PlannedLoanPayment> = emptyList(),
    val cashTreatment: LoanCashTreatment = LoanCashTreatment.FULL_HISTORY,
    val initialCashImpactMinor: Long = principalMinor,
    val reconciledBalanceMinor: Long? = null,
    val reconciledEpochDay: Long? = null,
    val purpose: LoanPurpose = LoanPurpose.CASH,
    val downPaymentMinor: Long = 0,
    /** Signed change to the selected account. Positive adds usable cash; negative removes it. */
    val initialAccountChangeMinor: Long = if (direction == LoanDirection.BORROWED) initialCashImpactMinor else -initialCashImpactMinor,
    val interestBasis: LoanInterestBasis = LoanInterestBasis.REDUCING,
    val dayCount: LoanDayCount = LoanDayCount.ACTUAL_365,
    val unpaidInterest: UnpaidInterest = UnpaidInterest.SEPARATE,
    val rateChanges: List<LoanRateChange> = emptyList(),
    val fees: List<LoanFee> = emptyList(),
    /** The part of the principal that stays for the last payment. */
    val balloonMinor: Long = 0
)

@Serializable
enum class LoanPaymentOrigin { MANUAL, HISTORICAL_RECONCILIATION }

/** An advance makes a running account larger, in the direction it was opened. */
@Serializable
enum class LoanEntryKind { REPAYMENT, ADVANCE }

@Serializable
data class LoanPayment(
    val id: String,
    val loanId: String,
    val amountMinor: Long,
    val principalMinor: Long,
    val interestMinor: Long,
    val account: String,
    val epochDay: Long,
    val note: String = "",
    val scheduledDueEpochDay: Long? = null,
    val affectsCashBalance: Boolean = true,
    val origin: LoanPaymentOrigin = LoanPaymentOrigin.MANUAL,
    /** What [account] really paid or received, in its currency. Only when it holds another currency than the entry. */
    val accountAmountMinor: Long? = null,
    val kind: LoanEntryKind = LoanEntryKind.REPAYMENT
)
