package com.venusta.app.ledger

import com.venusta.app.data.Loan
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanEntryKind
import com.venusta.app.data.LoanPayment
import com.venusta.app.data.LoanPlanType
import com.venusta.app.data.LoanPurpose
import com.venusta.app.data.accountName
import java.time.LocalDate

/** Explains the start of a loan. */
internal fun explainLoan(activity: FinanceActivity, book: PersonalBook, dateText: String, today: LocalDate): ActivityExplanation {
    val state = book.state
    val loan = state.loans.first { it.id == activity.loanId }
    val borrowed = loan.direction == LoanDirection.BORROWED
    val effect = Effect(book, RecordRef(RecordKind.LOAN, loan.id))
    val cash = effect.available
    val currency = book.loanAccount(loan).currency
    val accountName = state.accountName(loan.account)
    val financedPurchase = loan.purpose != LoanPurpose.CASH
    val standing = loanStanding(loan, state, today)
    val interest = loanAccruedInterest(loan, state, today)
    val remaining = standing.owedMinor
    val principalLeft = remaining - interest
    val summary = when {
        financedPurchase && cash < 0 -> "You financed a ${loan.purpose.label.lowercase()}. The financed amount became debt and was not added to your cash. Only the recorded down payment left $accountName."
        financedPurchase -> "This records the remaining ${loan.purpose.label.lowercase()} debt without replaying the old purchase or adding the financed amount as cash. Overall is unchanged."
        borrowed && cash == 0L -> "This records what you still owe without adding old borrowed money to today's account. The debt reduces Personal, but Overall is unchanged."
        borrowed -> "The selected borrowed cash was added to $accountName, so Overall increased. It is not income. The debt grew by the same amount, so only its interest reduces Personal."
        cash == 0L -> "This records money still owed to you without removing historical cash from today's account again. The receivable increases Personal."
        else -> "You lent money from $accountName, so Overall decreased. The remaining amount owed to you is kept as a receivable in Personal."
    }
    val contractLines = mutableListOf(
        CalculationLine("Date recorded", dateText),
        CalculationLine(if (financedPurchase) "Financed amount" else "Original loan amount", if (financedPurchase) "This amount became debt; it was not deposited into an account." else "The principal in the loan agreement.", loan.principalMinor, CalculationTone.NEUTRAL, showSign = false, currencyCode = currency),
        CalculationLine("Loan type", loan.purpose.label),
        CalculationLine("Cash-history choice", loan.cashTreatment.label)
    )
    if (financedPurchase) contractLines += CalculationLine("Initial / down payment", if (cash < 0) "Recorded as paid from $accountName." else "Saved for reference only; historical cash was not replayed.", loan.downPaymentMinor, if (cash < 0) CalculationTone.NEGATIVE else CalculationTone.NEUTRAL, showSign = false, currencyCode = currency)
    loan.reconciledBalanceMinor?.let {
        val reconciledDate = loan.reconciledEpochDay?.let(LocalDate::ofEpochDay)?.format(shortDate).orEmpty()
        contractLines += CalculationLine("Lender balance used", "The balance entered from the lender on $reconciledDate is the starting point for later calculations.", it, CalculationTone.ACCENT, showSign = false, currencyCode = currency)
    }

    return ActivityExplanation(
        title = activity.title,
        subtitle = "${if (borrowed) "Borrowed money" else "Money lent"} • $dateText",
        summary = summary,
        headlineLabel = "Cash change",
        headlineAmountMinor = cash,
        headlineCurrency = effect.currency,
        headlineTone = signedTone(cash),
        headlineZeroText = "No cash added",
        sections = listOf(
            CalculationSection("What was recorded", "The loan agreement and the cash-history choice", contractLines),
            CalculationSection(
                "What changed on Home",
                "Available cash and the loan balance are intentionally separate",
                listOf(
                    CalculationLine("Overall balance", when { cash == 0L -> "No historical cash was added to or removed from today's account."; financedPurchase -> "Only the down payment left $accountName; financed principal was not added."; borrowed -> "The selected borrowed cash was added to $accountName."; else -> "The selected amount lent was removed from $accountName." }, cash, signedTone(cash), currencyCode = effect.currency),
                    CalculationLine("Personal", when {
                        effect.personal == 0L -> "The money and the loan changed by the same amount, so what you own minus what you owe did not change."
                        borrowed -> "The debt reduces Personal${if (financedPurchase && cash < 0) ", and so does the down payment" else ""}. No borrowed money was added to an account."
                        else -> "The amount owed to you increases Personal. No money was taken from an account."
                    }, effect.personal, signedTone(effect.personal), currencyCode = currency),
                    CalculationLine("Income and Spent", if (financedPurchase && cash < 0) "The financed principal is excluded. The down payment is included in Spent; interest is included when paid." else "Loan principal is excluded from both. Interest is counted only when it is earned or paid.", if (financedPurchase && cash < 0) loan.downPaymentMinor else 0L, if (financedPurchase && cash < 0) CalculationTone.NEGATIVE else CalculationTone.NEUTRAL, showSign = false, currencyCode = currency)
                )
            ),
            CalculationSection(
                "How the remaining amount is calculated",
                if (borrowed) "This is why the amount still owed may be higher than the original principal" else "This is the amount the borrower still needs to return",
                listOf(
                    CalculationLine("Remaining principal", "Original or reconciled principal minus recorded principal payments.", principalLeft, CalculationTone.NEUTRAL, showSign = false, currencyCode = currency),
                    CalculationLine("Accrued interest", "Interest accumulated up to today and not yet included in a payment.", interest, if (interest > 0) CalculationTone.NEGATIVE else CalculationTone.NEUTRAL, showSign = false, currencyCode = currency),
                    CalculationLine(if (standing.direction == LoanDirection.BORROWED) "Still owed" else "Still owed to you", "Remaining principal + accrued interest.", remaining, CalculationTone.ACCENT, showSign = false, currencyCode = currency)
                )
            )
        )
    )
}

/** Explains a payment of a loan. */
internal fun explainLoanPayment(activity: FinanceActivity, book: PersonalBook, dateText: String, today: LocalDate): ActivityExplanation {
    val state = book.state
    val loan = state.loans.first { it.id == activity.loanId }
    val payment = state.loanPayments.first { it.id == activity.loanPaymentId }
    if (loan.planType == LoanPlanType.OPEN) return explainRunningEntry(activity, loan, payment, book, dateText, today)
    val borrowed = loan.direction == LoanDirection.BORROWED
    val paymentAccountName = state.accountName(payment.account)
    val effect = Effect(book, RecordRef(RecordKind.LOAN_PAYMENT, payment.id))
    val cash = effect.available
    val currency = book.loanAccount(loan).currency
    val remaining = loanStanding(loan, state, today).owedMinor
    val summary = when {
        !payment.affectsCashBalance -> "This records a payment made in the past. It reduces the remaining loan and records the interest, but it does not remove money from today's account balance again."
        borrowed -> "You paid ${loan.counterparty} from $paymentAccountName. The principal reduced what you owe; the interest is the only part counted as spending."
        else -> "You received a payment from ${loan.counterparty} into $paymentAccountName. The principal reduced what they owe you; the interest is counted as income."
    }

    return ActivityExplanation(
        title = activity.title,
        subtitle = "Loan payment • $dateText",
        summary = summary,
        headlineLabel = if (payment.affectsCashBalance) "Cash change" else "Historical cash",
        headlineAmountMinor = cash,
        headlineCurrency = effect.currency,
        headlineTone = signedTone(cash),
        headlineZeroText = if (payment.affectsCashBalance) "No immediate cash change" else "Not changed again",
        sections = listOf(
            CalculationSection(
                "How the payment was divided",
                "Total payment = principal + interest",
                listOf(
                    CalculationLine("Total payment", "The complete amount recorded for this payment.", payment.amountMinor, CalculationTone.ACCENT, showSign = false, currencyCode = currency),
                    CalculationLine("Principal", "This reduces the ${if (borrowed) "debt" else "amount owed to you"}.", payment.principalMinor, CalculationTone.POSITIVE, showSign = false, currencyCode = currency),
                    CalculationLine("Interest", if (borrowed) "This is the borrowing cost and counts as spending." else "This is earned interest and counts as income.", payment.interestMinor, if (borrowed) CalculationTone.NEGATIVE else CalculationTone.POSITIVE, showSign = false, currencyCode = currency)
                ) + rateLine(currency, payment.amountMinor, effect.currency, payment.accountAmountMinor)
            ),
            CalculationSection(
                "What changed on Home",
                "Cash and debt are tracked separately",
                listOf(
                    CalculationLine("Overall balance", if (payment.affectsCashBalance) effect.availableText(if (borrowed) "The complete payment left $paymentAccountName." else "The complete payment entered $paymentAccountName.") else "This past cash movement is not applied to today's account balance again.", cash, signedTone(cash), currencyCode = effect.currency),
                    CalculationLine("Personal", when {
                        !payment.affectsCashBalance -> "The loan became smaller, and no money left or entered an account."
                        borrowed -> "Principal moves value from your account to the debt, so it changes nothing. Only the interest reduces Personal."
                        else -> "Principal moves value from the loan to your account, so it changes nothing. Only the interest increases Personal."
                    }, effect.personal, signedTone(effect.personal), currencyCode = currency),
                    CalculationLine("Still ${if (borrowed) "owed" else "owed to you"}", "Remaining principal plus accrued interest after all recorded payments.", remaining, CalculationTone.ACCENT, showSign = false, currencyCode = currency)
                )
            ),
            CalculationSection(
                "Where it appears",
                "Principal is not income or spending",
                listOf(CalculationLine(if (borrowed) "Interest in Spent" else "Interest in Income", if (borrowed) "Only the interest portion is added to expense reports." else "Only the interest portion is added to income reports.", payment.interestMinor, if (borrowed) CalculationTone.NEGATIVE else CalculationTone.POSITIVE, showSign = false, currencyCode = currency))
            )
        )
    )
}

/** Explains money between the user and a friend on their running account. */
private fun explainRunningEntry(activity: FinanceActivity, loan: Loan, payment: LoanPayment, book: PersonalBook, dateText: String, today: LocalDate): ActivityExplanation {
    val effect = Effect(book, RecordRef(RecordKind.LOAN_PAYMENT, payment.id))
    val currency = book.loanAccount(loan).currency
    val moneyOut = (loan.direction == LoanDirection.LENT) == (payment.kind == LoanEntryKind.ADVANCE)
    val standing = loanStanding(loan, book.state, today)
    val account = book.state.accountName(payment.account)
    return ActivityExplanation(
        title = activity.title,
        subtitle = "Running account • $dateText",
        summary = if (moneyOut) "You gave money to ${loan.counterparty}. It is not spending: it goes on your account with them." else "You got money from ${loan.counterparty}. It is not income: it goes on your account with them.",
        headlineLabel = "Cash change",
        headlineAmountMinor = effect.available,
        headlineCurrency = effect.currency,
        headlineTone = signedTone(effect.available),
        sections = listOf(
            CalculationSection("What changed on Home", lines = listOf(
                CalculationLine("Overall balance", effect.availableText(if (moneyOut) "The money left $account." else "The money entered $account."), effect.available, signedTone(effect.available), currencyCode = effect.currency),
                CalculationLine("Personal", "The money and what is owed changed by the same amount, so what you own minus what you owe did not change.", effect.personal, signedTone(effect.personal), currencyCode = currency),
                CalculationLine(if (standing.direction == LoanDirection.BORROWED) "You owe ${loan.counterparty}" else "${loan.counterparty} owes you", "Everything on this account until today.", standing.owedMinor, CalculationTone.ACCENT, showSign = false, currencyCode = currency)
            ) + rateLine(currency, payment.amountMinor, effect.currency, payment.accountAmountMinor))
        )
    )
}
