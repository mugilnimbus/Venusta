package com.venusta.app.integration

import com.venusta.app.data.AccountTransfer
import com.venusta.app.data.BalanceCheck
import com.venusta.app.data.Budget
import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.DEFAULT_CASH_ACCOUNT_ID
import com.venusta.app.data.DEFAULT_CREDIT_CARD_ACCOUNT_ID
import com.venusta.app.data.EntryAttachment
import com.venusta.app.data.ExpenseSet
import com.venusta.app.data.FinanceRepository
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.FriendGroup
import com.venusta.app.data.Investment
import com.venusta.app.data.InvestmentAccount
import com.venusta.app.data.InvestmentAccountType
import com.venusta.app.data.InvestmentEntry
import com.venusta.app.data.InvestmentEntryType
import com.venusta.app.data.InvestmentKind
import com.venusta.app.data.InvestmentValuation
import com.venusta.app.data.LedgerCategory
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanCashTreatment
import com.venusta.app.data.LoanDayCount
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanEntryKind
import com.venusta.app.data.LoanFee
import com.venusta.app.data.LoanInterestBasis
import com.venusta.app.data.LoanPayment
import com.venusta.app.data.LoanPlanType
import com.venusta.app.data.LoanPurpose
import com.venusta.app.data.LoanRateChange
import com.venusta.app.data.UnpaidInterest
import com.venusta.app.data.MonthLock
import com.venusta.app.data.PlannedLoanPayment
import com.venusta.app.data.ScheduledPayment
import com.venusta.app.data.Settlement
import com.venusta.app.data.SharedExpense
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionLineItem
import com.venusta.app.data.TransactionType

/** A ledger with at least one record of every kind, for tests that must not miss one. */
internal object LedgerWithEverything {
    private val day = 20_800L
    private fun id(name: String) = FinanceRepository.stableId("fixture:$name")
    private val receipt = EntryAttachment(id("receipt"), "receipt.txt", "image/png", 8, "iVBORw0KGgo=")

    val ledger = FinanceState(
        ownerName = "Asha", currencyCode = "EUR", monthStartDay = 5,
        financialAccounts = FinanceState.defaultFinancialAccounts +
            FinancialAccount(id("wallet"), "Dollar wallet", FinancialAccountType.DIGITAL_WALLET, openingBalanceMinor = 5_000, openingEpochDay = day - 400, currencyCode = "USD"),
        categories = listOf(LedgerCategory(id("music"), "Music", TransactionType.EXPENSE)),
        expenseSets = listOf(ExpenseSet(id("trip"), "Trip", "Summer")),
        budgets = listOf(Budget("Food", 45_000)),
        transactions = listOf(
            Transaction(id("salary"), 250_000, TransactionType.INCOME, "Salary", DEFAULT_BANK_ACCOUNT_ID, day - 10),
            Transaction(id("shop"), 1_760, TransactionType.EXPENSE, "Mixed", DEFAULT_BANK_ACCOUNT_ID, day, "Milk & Brot für 2 – ₹", id("trip"), listOf(receipt),
                listOf(TransactionLineItem(id("milk"), "Milk", 420, "Food"), TransactionLineItem(id("bus"), "Bus", 1_340, "Transport")), minuteOfDay = 615, paymentMethod = "Card"),
            Transaction(id("phone-paid"), 899, TransactionType.EXPENSE, "Bills", DEFAULT_CREDIT_CARD_ACCOUNT_ID, day - 3, scheduledPaymentId = id("phone"), scheduledDueEpochDay = day - 3)
        ),
        transfers = listOf(AccountTransfer(id("top-up"), 5_000, DEFAULT_BANK_ACCOUNT_ID, id("wallet"), day - 3, "Top up", receivedMinor = 5_400)),
        loans = listOf(
            Loan(id("car"), "Car bank", LoanDirection.BORROWED, 1_000_000, DEFAULT_BANK_ACCOUNT_ID, day - 200, planType = LoanPlanType.EMI, annualInterestBps = 950,
                termMonths = 60, dueDay = 5, monthlyPaymentMinor = 21_000, purpose = LoanPurpose.VEHICLE, cashTreatment = LoanCashTreatment.LIABILITY_ONLY, initialCashImpactMinor = 0),
            Loan(id("ravi"), "Ravi", LoanDirection.LENT, 50_000, DEFAULT_CASH_ACCOUNT_ID, day - 60, planType = LoanPlanType.CUSTOM,
                customRepayments = listOf(PlannedLoanPayment(id("ravi-1"), day + 30, 50_000))),
            Loan(id("house"), "House bank", LoanDirection.BORROWED, 20_000_000, DEFAULT_BANK_ACCOUNT_ID, day - 100, planType = LoanPlanType.BALLOON, annualInterestBps = 350, termMonths = 300,
                dueDay = 1, purpose = LoanPurpose.PROPERTY, cashTreatment = LoanCashTreatment.LIABILITY_ONLY, initialCashImpactMinor = 0, dayCount = LoanDayCount.EQUAL_MONTHS,
                unpaidInterest = UnpaidInterest.ADDED, rateChanges = listOf(LoanRateChange(day + 300, 420, monthlyPaymentMinor = 110_000)),
                fees = listOf(LoanFee(id("house-fee"), day - 100, 150_000, DEFAULT_BANK_ACCOUNT_ID)), balloonMinor = 5_000_000),
            Loan(id("shop"), "Shop", LoanDirection.BORROWED, 60_000, DEFAULT_BANK_ACCOUNT_ID, day - 20, planType = LoanPlanType.EMI, annualInterestBps = 600, termMonths = 6, interestBasis = LoanInterestBasis.FLAT),
            Loan(id("noor"), "Noor", LoanDirection.LENT, 5_000, DEFAULT_CASH_ACCOUNT_ID, day - 10, planType = LoanPlanType.OPEN)
        ),
        loanPayments = listOf(LoanPayment(id("car-1"), id("car"), 21_000, 13_000, 8_000, DEFAULT_BANK_ACCOUNT_ID, day - 5),
            LoanPayment(id("noor-1"), id("noor"), 3_000, 3_000, 0, DEFAULT_CASH_ACCOUNT_ID, day - 4, kind = LoanEntryKind.ADVANCE)),
        scheduledPayments = listOf(ScheduledPayment(id("phone"), "Phone bill", 899, "Bills", DEFAULT_CREDIT_CARD_ACCOUNT_ID, day - 33, completedDueEpochDays = listOf(day - 33, day - 3))),
        investments = listOf(Investment(id("cafe"), "Cafe", InvestmentKind.STARTUP, ownershipBps = 2_500, startEpochDay = day - 200)),
        investmentAccounts = listOf(InvestmentAccount(id("till"), id("cafe"), "Till", InvestmentAccountType.CASH)),
        investmentEntries = listOf(InvestmentEntry(id("capital"), id("cafe"), InvestmentEntryType.CONTRIBUTION, 100_000, "Capital", personalAccountId = DEFAULT_BANK_ACCOUNT_ID,
            investmentAccountId = id("till"), epochDay = day - 200)),
        investmentValuations = listOf(InvestmentValuation(id("value"), id("cafe"), 130_000, day)),
        balanceChecks = listOf(BalanceCheck(id("check"), DEFAULT_BANK_ACCOUNT_ID, day, 90_000)),
        monthLocks = listOf(MonthLock(id("lock"), "2026-01", 1_770_000_000_000)),
        groups = listOf(FriendGroup(id("flat"), "Flat", listOf("Asha", "Meera"),
            expenses = listOf(SharedExpense(id("power"), "Electricity", 3_000, "Asha", listOf("Asha", "Meera"), day, category = "Bills")),
            settlements = listOf(Settlement(id("settled"), "Meera", "Asha", 1_000, day - 1, account = id("wallet"), accountAmountMinor = 1_080))))
    )
}
