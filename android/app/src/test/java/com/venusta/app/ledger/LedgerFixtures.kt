package com.venusta.app.ledger

import com.venusta.app.data.AccountTransfer
import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.DEFAULT_CASH_ACCOUNT_ID
import com.venusta.app.data.DEFAULT_CREDIT_CARD_ACCOUNT_ID
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FriendGroup
import com.venusta.app.data.Investment
import com.venusta.app.data.InvestmentEntry
import com.venusta.app.data.InvestmentEntryType
import com.venusta.app.data.InvestmentKind
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanCashTreatment
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanPayment
import com.venusta.app.data.LoanPurpose
import com.venusta.app.data.Settlement
import com.venusta.app.data.SharedExpense
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionLineItem
import com.venusta.app.data.TransactionType
import java.time.LocalDate

/** Every record kind, with openings, a reconciled loan, a group and investments. Shared by the ledger tests. */
internal fun mixedLedgerState(): FinanceState {
    val accounts = FinanceState.defaultFinancialAccounts.map { account ->
        when (account.id) {
            DEFAULT_BANK_ACCOUNT_ID -> account.copy(openingBalanceMinor = 50_000, openingEpochDay = fixtureDay(2, 1))
            DEFAULT_CREDIT_CARD_ACCOUNT_ID -> account.copy(openingBalanceMinor = 10_000)
            else -> account
        }
    }
    val group = FriendGroup(
        "g-trip", "Trip", listOf("You", "Ana", "Ben"),
        expenses = listOf(
            SharedExpense("se-dinner", "Dinner", 1_000, "You", listOf("You", "Ana", "Ben"), fixtureDay(4, 1), category = "Food", account = "Bank"),
            SharedExpense("se-taxi", "Taxi", 900, "Ana", listOf("You", "Ana", "Ben"), fixtureDay(4, 2), category = "Transport", account = "Bank"),
            SharedExpense("se-refund", "Deposit back", 600, "You", listOf("You", "Ana"), fixtureDay(4, 3),
                type = TransactionType.INCOME, category = "Refund", account = "Bank"),
            SharedExpense("se-others", "Their lunch", 400, "Ana", listOf("Ana", "Ben"), fixtureDay(4, 4), category = "Food", account = "Bank")
        ),
        settlements = listOf(
            Settlement("st-out", "You", "Ana", 500, fixtureDay(4, 10)),
            Settlement("st-in", "Ana", "You", 200, fixtureDay(4, 11), account = DEFAULT_CASH_ACCOUNT_ID),
            Settlement("st-others", "Ana", "Ben", 100, fixtureDay(4, 12))
        )
    )
    return FinanceState(
        financialAccounts = accounts,
        transactions = listOf(
            Transaction("t-before", 700, TransactionType.EXPENSE, "Food", "Bank", fixtureDay(1, 15)),
            Transaction("t-salary", 300_000, TransactionType.INCOME, "Salary", "Bank", fixtureDay(3, 1)),
            Transaction("t-food", 1_250, TransactionType.EXPENSE, "Food", "Bank", fixtureDay(3, 2)),
            Transaction("t-items", 1_760, TransactionType.EXPENSE, "Mixed", "bank", fixtureDay(3, 3), lineItems = listOf(
                TransactionLineItem("li-1", "Milk", 420, "Food"),
                TransactionLineItem("li-2", "Bus", 350, "Transport"),
                TransactionLineItem("li-3", "Bread", 990, "Food")
            )),
            Transaction("t-card", 4_000, TransactionType.EXPENSE, "Shopping", "Credit card", fixtureDay(3, 4)),
            Transaction("t-wallet", 300, TransactionType.EXPENSE, "Food", "Wallet X", fixtureDay(3, 5)),
            Transaction("t-zero", 0, TransactionType.EXPENSE, "Food", "Bank", fixtureDay(3, 6))
        ),
        transfers = listOf(
            AccountTransfer("tr-cash", 2_000, "Bank", "Cash", fixtureDay(3, 7)),
            AccountTransfer("tr-card", 3_000, "Bank", DEFAULT_CREDIT_CARD_ACCOUNT_ID, fixtureDay(3, 8))
        ),
        groups = listOf(group),
        loans = listOf(
            Loan("l-cash", "Bank Co", LoanDirection.BORROWED, 100_000, "Bank", fixtureDay(2, 1)),
            Loan("l-old", "Uncle", LoanDirection.BORROWED, 50_000, "Bank", fixtureDay(2, 2),
                cashTreatment = LoanCashTreatment.LIABILITY_ONLY, initialCashImpactMinor = 0),
            Loan("l-car", "Auto Finance", LoanDirection.BORROWED, 800_000, "Bank", fixtureDay(2, 5),
                purpose = LoanPurpose.VEHICLE, downPaymentMinor = 200_000, initialAccountChangeMinor = -200_000),
            Loan("l-lent", "Sam", LoanDirection.LENT, 50_000, "Cash", fixtureDay(2, 10)),
            Loan("l-rec", "Card Bank", LoanDirection.BORROWED, 100_000, "Bank", fixtureDay(2, 1),
                reconciledBalanceMinor = 85_000, reconciledEpochDay = fixtureDay(4, 1))
        ),
        loanPayments = listOf(
            LoanPayment("lp-1", "l-cash", 12_000, 10_000, 2_000, "Bank", fixtureDay(3, 1)),
            LoanPayment("lp-old", "l-cash", 6_000, 5_000, 1_000, "Bank", fixtureDay(3, 15), affectsCashBalance = false),
            LoanPayment("lp-lent", "l-lent", 5_500, 5_000, 500, "Cash", fixtureDay(3, 20)),
            LoanPayment("lp-rec-1", "l-rec", 10_000, 10_000, 0, "Bank", fixtureDay(3, 1)),
            LoanPayment("lp-rec-2", "l-rec", 5_000, 5_000, 0, "Bank", fixtureDay(5, 1)),
            LoanPayment("lp-orphan", "l-gone", 5_000, 5_000, 0, "Bank", fixtureDay(3, 1))
        ),
        investments = listOf(
            Investment("inv-index", "Index fund", InvestmentKind.PASSIVE, startEpochDay = fixtureDay(5, 1)),
            Investment("inv-cafe", "Cafe", InvestmentKind.STARTUP, startEpochDay = fixtureDay(5, 1))
        ),
        investmentEntries = listOf(
            InvestmentEntry("ie-in", "inv-index", InvestmentEntryType.CONTRIBUTION, 20_000, "Capital",
                personalAccountId = DEFAULT_BANK_ACCOUNT_ID, epochDay = fixtureDay(5, 1)),
            InvestmentEntry("ie-fee", "inv-index", InvestmentEntryType.INVESTMENT_FEE, 500, "Fee",
                personalAccountId = DEFAULT_BANK_ACCOUNT_ID, epochDay = fixtureDay(5, 2)),
            InvestmentEntry("ie-div", "inv-index", InvestmentEntryType.DIVIDEND, 700, "Dividend",
                personalAccountId = DEFAULT_BANK_ACCOUNT_ID, epochDay = fixtureDay(5, 3)),
            InvestmentEntry("ie-gain", "inv-index", InvestmentEntryType.INVESTMENT_SALE, 15_000, "Sale",
                personalAccountId = DEFAULT_BANK_ACCOUNT_ID, basisMinor = 10_000, epochDay = fixtureDay(6, 1)),
            InvestmentEntry("ie-loss", "inv-index", InvestmentEntryType.INVESTMENT_SALE, 4_000, "Sale",
                personalAccountId = DEFAULT_CASH_ACCOUNT_ID, basisMinor = 5_000, epochDay = fixtureDay(6, 2)),
            InvestmentEntry("ie-cafe-in", "inv-cafe", InvestmentEntryType.CONTRIBUTION, 30_000, "Capital",
                epochDay = fixtureDay(5, 5)),
            InvestmentEntry("ie-cafe-salary", "inv-cafe", InvestmentEntryType.OWNER_SALARY, 2_500, "Salary",
                personalAccountId = DEFAULT_BANK_ACCOUNT_ID, investmentAccountId = "ia-cafe-bank", epochDay = fixtureDay(6, 5)),
            InvestmentEntry("ie-rent", "inv-cafe", InvestmentEntryType.OPERATING_EXPENSE, 2_000, "Rent",
                investmentAccountId = "ia-cafe-bank", epochDay = fixtureDay(5, 4))
        )
    )
}

internal fun fixtureDay(month: Int, dayOfMonth: Int): Long = LocalDate.of(2026, month, dayOfMonth).toEpochDay()
