package com.venusta.app

import com.venusta.app.data.AccountTransfer
import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.DEFAULT_CASH_ACCOUNT_ID
import com.venusta.app.data.DEFAULT_CREDIT_CARD_ACCOUNT_ID
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.FriendGroup
import com.venusta.app.data.GroupMemberAccount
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
import com.venusta.app.domain.CanonicalId
import com.venusta.app.domain.CurrencyUnit
import com.venusta.app.domain.JournalDraft
import com.venusta.app.domain.JournalSourceType
import com.venusta.app.domain.LedgerAccountClass
import com.venusta.app.domain.LedgerAccountSubtype
import com.venusta.app.domain.LedgerBookType
import com.venusta.app.domain.MoneyBag
import com.venusta.app.data.LedgerCategory
import com.venusta.app.domain.BusinessMoment
import com.venusta.app.domain.JournalPostingDraft
import com.venusta.app.domain.LedgerAccount
import com.venusta.app.domain.Money
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class LedgerConversionTest {

    // ---------- single-record rows ----------

    @Test
    fun anExpenseTakesMoneyFromTheAccountAndChargesItsCategory() {
        // Row: Transaction EXPENSE, amount a -> A -a; expense category +a; TRANSACTION
        val state = FinanceState(transactions = listOf(
            Transaction("t-food", 1_250, TransactionType.EXPENSE, "Food", "Bank", day(3, 2))
        ))
        val conversion = ledgerConversion(state)
        val tx = conversion.only(JournalSourceType.TRANSACTION)
        assertPostings(conversion, tx, mapOf(
            conversion.bank() to -1_250L,
            conversion.named("Food", LedgerAccountClass.EXPENSE) to 1_250L
        ))
        assertEquals("expense category subtype", LedgerAccountSubtype.CATEGORY_EXPENSE,
            conversion.accounts.single { it.name == "Food" && it.accountClass == LedgerAccountClass.EXPENSE }.subtype)
    }

    @Test
    fun anIncomeAddsMoneyToTheAccountAndCreditsItsCategory() {
        // Row: Transaction INCOME, amount a -> A +a; income category -a; TRANSACTION
        val state = FinanceState(transactions = listOf(
            Transaction("t-salary", 300_000, TransactionType.INCOME, "Salary", "Bank", day(3, 1))
        ))
        val conversion = ledgerConversion(state)
        val tx = conversion.only(JournalSourceType.TRANSACTION)
        assertPostings(conversion, tx, mapOf(
            conversion.bank() to 300_000L,
            conversion.named("Salary", LedgerAccountClass.INCOME) to -300_000L
        ))
    }

    @Test
    fun itemisedExpenseSplitsByCategoryOnlyWhenTheLineItemsAddUpExactly() {
        // Row: Transaction EXPENSE with line items -> one expense posting per line-item category
        // when the items add up to a exactly (same category summed); otherwise one posting to `category`
        val items = listOf(
            TransactionLineItem("li-1", "Milk", 420, "Food"),
            TransactionLineItem("li-2", "Bus", 350, "Transport"),
            TransactionLineItem("li-3", "Bread", 990, "Food")
        )
        val matching = FinanceState(transactions = listOf(
            Transaction("t-items", 1_760, TransactionType.EXPENSE, "Mixed", "Bank", day(3, 3), lineItems = items)
        ))
        val c1 = ledgerConversion(matching)
        assertPostings(c1, c1.only(JournalSourceType.TRANSACTION), mapOf(
            c1.bank() to -1_760L,
            c1.named("Food", LedgerAccountClass.EXPENSE) to 1_410L,
            c1.named("Transport", LedgerAccountClass.EXPENSE) to 350L
        ))

        val notMatching = FinanceState(transactions = listOf(
            Transaction("t-items", 1_760, TransactionType.EXPENSE, "Mixed", "Bank", day(3, 3), lineItems = items.take(2))
        ))
        val c2 = ledgerConversion(notMatching)
        assertPostings(c2, c2.only(JournalSourceType.TRANSACTION), mapOf(
            c2.bank() to -1_760L,
            c2.named("Mixed", LedgerAccountClass.EXPENSE) to 1_760L
        ))
    }

    @Test
    fun aTransferMovesMoneyOutOfFromAndIntoToForAssetsAndCreditCards() {
        // Row: AccountTransfer a -> from -a; to +a (same for assets and liabilities); TRANSFER
        val state = FinanceState(transfers = listOf(
            AccountTransfer("tr-cash", 2_000, "Bank", "Cash", day(3, 4)),
            AccountTransfer("tr-card", 3_000, "Bank", DEFAULT_CREDIT_CARD_ACCOUNT_ID, day(3, 5))
        ))
        val conversion = ledgerConversion(state)
        val cash = conversion.accountIdForAccount.getValue(DEFAULT_CASH_ACCOUNT_ID)
        val card = conversion.accountIdForAccount.getValue(DEFAULT_CREDIT_CARD_ACCOUNT_ID)
        assertPostings(conversion, conversion.touching(JournalSourceType.TRANSFER, cash), mapOf(
            conversion.bank() to -2_000L, cash to 2_000L
        ))
        assertPostings(conversion, conversion.touching(JournalSourceType.TRANSFER, card), mapOf(
            conversion.bank() to -3_000L, card to 3_000L
        ))
        val cardAccount = conversion.accounts.single { it.id == card }
        assertEquals("credit card class", LedgerAccountClass.LIABILITY, cardAccount.accountClass)
        assertEquals("credit card subtype", LedgerAccountSubtype.CREDIT_CARD, cardAccount.subtype)
    }

    @Test
    fun aGroupExpensePaidByTheOwnerChargesTheOwnerShareAndGivesTheRemainderCentToTheFirstSortedMember() {
        // Row: SharedExpense EXPENSE paid by the owner -> A -a; owner category +ownerShare; each other participant +theirShare
        val group = FriendGroup("g-trip", "Trip", listOf("You", "Ana", "Ben"), expenses = listOf(
            SharedExpense("se-dinner", "Dinner", 1_000, "You", listOf("You", "Ana", "Ben"), day(4, 1), category = "Food", account = "Bank")
        ))
        val state = FinanceState(groups = listOf(group))
        val conversion = ledgerConversion(state)
        val members = conversion.accountIdsForGroup.getValue("g-trip")
        assertEquals("counterparty accounts exist for every member except the owner", setOf("Ana", "Ben"), members.keys)
        // Sorted participants: Ana, Ben, You -> Ana 334, Ben 333, You 333
        assertPostings(conversion, conversion.only(JournalSourceType.GROUP_ENTRY), mapOf(
            conversion.bank() to -1_000L,
            conversion.named("Food", LedgerAccountClass.EXPENSE) to 333L,
            members.getValue("Ana") to 334L,
            members.getValue("Ben") to 333L
        ))
        val ana = conversion.accounts.single { it.id == members.getValue("Ana") }
        assertEquals("counterparty name", "Ana in Trip", ana.name)
        assertEquals("counterparty subtype", LedgerAccountSubtype.ACCOUNTS_RECEIVABLE, ana.subtype)
    }

    @Test
    fun aGroupExpensePaidByAnotherMemberChargesTheOwnerShareAndOwesThePayer() {
        // Row: SharedExpense EXPENSE paid by another member, owner participates -> category +ownerShare; payer -ownerShare
        val group = FriendGroup("g-trip", "Trip", listOf("You", "Ana", "Ben"), expenses = listOf(
            SharedExpense("se-taxi", "Taxi", 900, "Ana", listOf("You", "Ana", "Ben"), day(4, 2), category = "Transport", account = "Bank")
        ))
        val conversion = ledgerConversion(FinanceState(groups = listOf(group)))
        val members = conversion.accountIdsForGroup.getValue("g-trip")
        assertPostings(conversion, conversion.only(JournalSourceType.GROUP_ENTRY), mapOf(
            conversion.named("Transport", LedgerAccountClass.EXPENSE) to 300L,
            members.getValue("Ana") to -300L
        ))
    }

    @Test
    fun aGroupIncomeReceivedByTheOwnerReversesEverySignAndUsesAnIncomeCategory() {
        // Row: SharedExpense INCOME -> the same with every sign reversed, income category
        val group = FriendGroup("g-trip", "Trip", listOf("You", "Ana"), expenses = listOf(
            SharedExpense("se-refund", "Deposit back", 600, "You", listOf("You", "Ana"), day(4, 3),
                type = TransactionType.INCOME, category = "Refund", account = "Bank")
        ))
        val conversion = ledgerConversion(FinanceState(groups = listOf(group)))
        val members = conversion.accountIdsForGroup.getValue("g-trip")
        assertPostings(conversion, conversion.only(JournalSourceType.GROUP_ENTRY), mapOf(
            conversion.bank() to 600L,
            conversion.named("Refund", LedgerAccountClass.INCOME) to -300L,
            members.getValue("Ana") to -300L
        ))
    }

    @Test
    fun aSettlementMovesTheSettlementAccountAndTheCounterpartyInTheDirectionPaid() {
        // Rows: Settlement owner -> X: settlement account -a, X +a; Settlement X -> owner: settlement account +a, X -a
        val group = FriendGroup("g-trip", "Trip", listOf("You", "Ana"), settlements = listOf(
            Settlement("st-out", "You", "Ana", 500, day(4, 10)),
            Settlement("st-in", "Ana", "You", 200, day(4, 11), account = DEFAULT_CASH_ACCOUNT_ID)
        ))
        val conversion = ledgerConversion(FinanceState(groups = listOf(group)))
        val ana = conversion.accountIdsForGroup.getValue("g-trip").getValue("Ana")
        val cash = conversion.accountIdForAccount.getValue(DEFAULT_CASH_ACCOUNT_ID)
        // st-out has no account: settlementAccountId falls back to the default Bank account
        assertPostings(conversion, conversion.touching(JournalSourceType.GROUP_SETTLEMENT, conversion.bank()), mapOf(
            conversion.bank() to -500L, ana to 500L
        ))
        assertPostings(conversion, conversion.touching(JournalSourceType.GROUP_SETTLEMENT, cash), mapOf(
            cash to 200L, ana to -200L
        ))
    }

    @Test
    fun aSettlementBetweenTwoOtherMembersIsSkippedNotPosted() {
        // Row: Settlement between two other members -> no transaction; skipped
        val group = FriendGroup("g-trip", "Trip", listOf("You", "Ana", "Ben"), settlements = listOf(
            Settlement("st-others", "Ana", "Ben", 100, day(4, 12))
        ))
        val conversion = ledgerConversion(FinanceState(groups = listOf(group)))
        assertNoTransactions(conversion, JournalSourceType.GROUP_SETTLEMENT)
        assertSkipped(conversion, "st-others")
    }

    @Test
    fun aBorrowedCashLoanCreditsTheLoanAndAddsTheCashToTheAccount() {
        // Row: Loan start, BORROWED, C = P, FULL_HISTORY, purpose CASH -> loan -P; A +C; no remainder
        val loan = Loan("l-cash", "Bank Co", LoanDirection.BORROWED, 100_000, "Bank", day(2, 1))
        val conversion = ledgerConversion(FinanceState(loans = listOf(loan)))
        val loanAccount = conversion.accountIdForLoan.getValue("l-cash")
        assertPostings(conversion, conversion.only(JournalSourceType.LOAN_ORIGINATION), mapOf(
            loanAccount to -100_000L, conversion.bank() to 100_000L
        ))
        val account = conversion.accounts.single { it.id == loanAccount }
        assertEquals("loan account name", "Loan from Bank Co", account.name)
        assertEquals("loan account class", LedgerAccountClass.LIABILITY, account.accountClass)
        assertEquals("loan account subtype", LedgerAccountSubtype.LOAN_PAYABLE, account.subtype)
    }

    @Test
    fun aLiabilityOnlyLoanPutsTheWholePrincipalAgainstOpeningBalancesAndLeavesCashAlone() {
        // Row: Loan start, BORROWED, C = 0 -> loan -P; A omitted; remainder P to "Opening balances"
        val loan = Loan("l-old", "Uncle", LoanDirection.BORROWED, 100_000, "Bank", day(2, 1),
            cashTreatment = LoanCashTreatment.LIABILITY_ONLY, initialCashImpactMinor = 0)
        val conversion = ledgerConversion(FinanceState(loans = listOf(loan)))
        assertPostings(conversion, conversion.only(JournalSourceType.LOAN_ORIGINATION), mapOf(
            conversion.accountIdForLoan.getValue("l-old") to -100_000L,
            conversion.named("Opening balances", LedgerAccountClass.EQUITY) to 100_000L
        ))
    }

    @Test
    fun aFinancedVehicleWithDownPaymentChargesTheFinancedPurchaseNotOpeningBalances() {
        // Row: Loan start, BORROWED, purpose != CASH, FULL_HISTORY -> loan -P; A +C; P - C to "Financed purchase: <purpose label>"
        val loan = Loan("l-car", "Auto Finance", LoanDirection.BORROWED, 800_000, "Bank", day(2, 5),
            purpose = LoanPurpose.VEHICLE, downPaymentMinor = 200_000, initialAccountChangeMinor = -200_000)
        val conversion = ledgerConversion(FinanceState(loans = listOf(loan)))
        assertPostings(conversion, conversion.only(JournalSourceType.LOAN_ORIGINATION), mapOf(
            conversion.accountIdForLoan.getValue("l-car") to -800_000L,
            conversion.bank() to -200_000L,
            conversion.named("Financed purchase: Vehicle finance", LedgerAccountClass.EXPENSE) to 1_000_000L
        ))
    }

    @Test
    fun aLentLoanCreatesAReceivableAndTakesTheCashFromTheAccount() {
        // Row: Loan start, LENT -> loan +P; A +C (C negative); remainder (0 here) omitted
        val loan = Loan("l-lent", "Sam", LoanDirection.LENT, 50_000, "Bank", day(2, 10))
        val conversion = ledgerConversion(FinanceState(loans = listOf(loan)))
        val loanAccount = conversion.accountIdForLoan.getValue("l-lent")
        assertPostings(conversion, conversion.only(JournalSourceType.LOAN_ORIGINATION), mapOf(
            loanAccount to 50_000L, conversion.bank() to -50_000L
        ))
        val account = conversion.accounts.single { it.id == loanAccount }
        assertEquals("lent loan name", "Loan to Sam", account.name)
        assertEquals("lent loan class", LedgerAccountClass.ASSET, account.accountClass)
        assertEquals("lent loan subtype", LedgerAccountSubtype.LOAN_RECEIVABLE, account.subtype)
    }

    @Test
    fun aRepaymentWithInterestPostsPrincipalToTheLoanAndInterestToExpense() {
        // Row: LoanPayment BORROWED, m, p -> loan +p; "Interest paid" +(m - p); A -m
        val state = FinanceState(
            loans = listOf(Loan("l-cash", "Bank Co", LoanDirection.BORROWED, 100_000, "Bank", day(2, 1))),
            loanPayments = listOf(LoanPayment("lp-1", "l-cash", 12_000, 10_000, 2_000, "Bank", day(3, 1)))
        )
        val conversion = ledgerConversion(state)
        assertPostings(conversion, conversion.only(JournalSourceType.LOAN_PAYMENT), mapOf(
            conversion.accountIdForLoan.getValue("l-cash") to 10_000L,
            conversion.named("Interest paid", LedgerAccountClass.EXPENSE) to 2_000L,
            conversion.bank() to -12_000L
        ))
    }

    @Test
    fun aHistoricalRepaymentWithoutCashEffectComesFromOpeningBalancesNotTheAccount() {
        // Row: LoanPayment BORROWED with affectsCashBalance = false -> "Opening balances" -m instead of A
        val state = FinanceState(
            loans = listOf(Loan("l-cash", "Bank Co", LoanDirection.BORROWED, 100_000, "Bank", day(2, 1))),
            loanPayments = listOf(LoanPayment("lp-old", "l-cash", 12_000, 10_000, 2_000, "Bank", day(3, 1), affectsCashBalance = false))
        )
        val conversion = ledgerConversion(state)
        assertPostings(conversion, conversion.only(JournalSourceType.LOAN_PAYMENT), mapOf(
            conversion.accountIdForLoan.getValue("l-cash") to 10_000L,
            conversion.named("Interest paid", LedgerAccountClass.EXPENSE) to 2_000L,
            conversion.named("Opening balances", LedgerAccountClass.EQUITY) to -12_000L
        ))
    }

    @Test
    fun aPaymentForAMissingLoanIsSkippedNotPosted() {
        // Row: LoanPayment for a loan ID that does not exist -> no transaction; skipped
        val state = FinanceState(loanPayments = listOf(LoanPayment("lp-orphan", "l-gone", 5_000, 5_000, 0, "Bank", day(3, 1))))
        val conversion = ledgerConversion(state)
        assertNoTransactions(conversion, JournalSourceType.LOAN_PAYMENT)
        assertSkipped(conversion, "lp-orphan")
    }

    @Test
    fun aLoanReconciliationMovesTheLoanToExactlyTheReconciledBalanceOnThatDay() {
        // Row: Loan reconciliation -> ADJUSTMENT dated max(reconciledEpochDay, start); loan to exactly R; other side "Opening balances"
        val state = FinanceState(
            loans = listOf(Loan("l-rec", "Bank Co", LoanDirection.BORROWED, 100_000, "Bank", day(2, 1),
                reconciledBalanceMinor = 85_000, reconciledEpochDay = day(4, 1))),
            loanPayments = listOf(LoanPayment("lp-rec", "l-rec", 10_000, 10_000, 0, "Bank", day(3, 1)))
        )
        val conversion = ledgerConversion(state)
        val loanAccount = conversion.accountIdForLoan.getValue("l-rec")
        val tx = conversion.only(JournalSourceType.ADJUSTMENT)
        assertEquals("adjustment date: expected reconciledEpochDay", day(4, 1), tx.moment.epochDay)
        assertPostings(conversion, tx, mapOf(
            loanAccount to 5_000L,
            conversion.named("Opening balances", LedgerAccountClass.EQUITY) to -5_000L
        ))
        assertEquals("loan balance at end of reconciliation day: expected -85000 (85000 owed)",
            -85_000L, conversion.postedBalance(loanAccount, day(4, 1)))
    }

    @Test
    fun anInvestmentContributionMovesCashIntoTheCostBasis() {
        // Row: InvestmentEntry CONTRIBUTION a -> personal account -a; investment cost +a; INVESTMENT
        val state = FinanceState(
            investments = listOf(Investment("inv-index", "Index fund", InvestmentKind.PASSIVE, startEpochDay = day(5, 1))),
            investmentEntries = listOf(InvestmentEntry("ie-in", "inv-index", InvestmentEntryType.CONTRIBUTION, 20_000, "Capital",
                personalAccountId = DEFAULT_BANK_ACCOUNT_ID, epochDay = day(5, 1)))
        )
        val conversion = ledgerConversion(state)
        val cost = conversion.accountIdForInvestment.getValue("inv-index")
        assertPostings(conversion, conversion.only(JournalSourceType.INVESTMENT), mapOf(
            conversion.bank() to -20_000L, cost to 20_000L
        ))
        val account = conversion.accounts.single { it.id == cost }
        assertEquals("cost account name", "Index fund (cost)", account.name)
        assertEquals("cost account subtype", LedgerAccountSubtype.INVESTMENT_COST_BASIS, account.subtype)
    }

    @Test
    fun aSaleReleasesBasisAndBooksTheGainOrLossAsTheDifference() {
        // Row: INVESTMENT_SALE a, basis b -> personal account +a; cost -b; "Investment gains and losses" -(a - b)
        val state = FinanceState(
            investments = listOf(Investment("inv-index", "Index fund", InvestmentKind.PASSIVE, startEpochDay = day(5, 1))),
            investmentEntries = listOf(
                InvestmentEntry("ie-gain", "inv-index", InvestmentEntryType.INVESTMENT_SALE, 15_000, "Sale",
                    personalAccountId = DEFAULT_BANK_ACCOUNT_ID, basisMinor = 10_000, epochDay = day(6, 1)),
                InvestmentEntry("ie-loss", "inv-index", InvestmentEntryType.INVESTMENT_SALE, 8_000, "Sale",
                    personalAccountId = DEFAULT_CASH_ACCOUNT_ID, basisMinor = 10_000, epochDay = day(6, 2))
            )
        )
        val conversion = ledgerConversion(state)
        val cost = conversion.accountIdForInvestment.getValue("inv-index")
        val gains = conversion.named("Investment gains and losses", LedgerAccountClass.INCOME)
        val cash = conversion.accountIdForAccount.getValue(DEFAULT_CASH_ACCOUNT_ID)
        assertPostings(conversion, conversion.touching(JournalSourceType.INVESTMENT, conversion.bank()), mapOf(
            conversion.bank() to 15_000L, cost to -10_000L, gains to -5_000L
        ))
        assertPostings(conversion, conversion.touching(JournalSourceType.INVESTMENT, cash), mapOf(
            cash to 8_000L, cost to -10_000L, gains to 2_000L
        ))
        assertEquals("gains account subtype", LedgerAccountSubtype.REALISED_GAIN,
            conversion.accounts.single { it.id == gains }.subtype)
    }

    @Test
    fun anInvestmentFeeIsAnExpenseNotACostBasisIncrease() {
        // Row: INVESTMENT_FEE a -> personal account -a; "Investment fees" +a
        val state = FinanceState(
            investments = listOf(Investment("inv-index", "Index fund", InvestmentKind.PASSIVE, startEpochDay = day(5, 1))),
            investmentEntries = listOf(InvestmentEntry("ie-fee", "inv-index", InvestmentEntryType.INVESTMENT_FEE, 500, "Fee",
                personalAccountId = DEFAULT_BANK_ACCOUNT_ID, epochDay = day(5, 2)))
        )
        val conversion = ledgerConversion(state)
        assertPostings(conversion, conversion.only(JournalSourceType.INVESTMENT), mapOf(
            conversion.bank() to -500L,
            conversion.named("Investment fees", LedgerAccountClass.EXPENSE) to 500L
        ))
    }

    @Test
    fun aDividendIsIncomeAndLeavesTheCostBasisAlone() {
        // Row: DIVIDEND a -> personal account +a; "Dividends" -a
        val state = FinanceState(
            investments = listOf(Investment("inv-index", "Index fund", InvestmentKind.PASSIVE, startEpochDay = day(5, 1))),
            investmentEntries = listOf(InvestmentEntry("ie-div", "inv-index", InvestmentEntryType.DIVIDEND, 700, "Dividend",
                personalAccountId = DEFAULT_BANK_ACCOUNT_ID, epochDay = day(5, 3)))
        )
        val conversion = ledgerConversion(state)
        assertPostings(conversion, conversion.only(JournalSourceType.INVESTMENT), mapOf(
            conversion.bank() to 700L,
            conversion.named("Dividends", LedgerAccountClass.INCOME) to -700L
        ))
    }

    @Test
    fun aBusinessOnlyEntryStaysOutOfThePersonalBook() {
        // Row: business-only entry types -> no transaction in the personal book; skipped with reason "business book"
        val state = FinanceState(
            investments = listOf(Investment("inv-cafe", "Cafe", InvestmentKind.STARTUP, startEpochDay = day(5, 1))),
            investmentEntries = listOf(InvestmentEntry("ie-rent", "inv-cafe", InvestmentEntryType.OPERATING_EXPENSE, 2_000, "Rent",
                investmentAccountId = "ia-cafe-bank", epochDay = day(5, 4)))
        )
        val conversion = ledgerConversion(state)
        assertNoTransactions(conversion, JournalSourceType.INVESTMENT)
        val skipped = conversion.skipped.filter { it.recordId == "ie-rent" }
        assertEquals("expected ie-rent skipped once, got ${conversion.skipped}", 1, skipped.size)
        assertEquals("skip reason", "business book", skipped.single().reason)
    }

    @Test
    fun aZeroAmountRecordIsSkippedInsteadOfPostingZeroLines() {
        // Row: any record whose postings would all be zero -> no transaction; skipped
        val state = FinanceState(transactions = listOf(
            Transaction("t-zero", 0, TransactionType.EXPENSE, "Food", "Bank", day(3, 2))
        ))
        val conversion = ledgerConversion(state)
        assertNoTransactions(conversion, JournalSourceType.TRANSACTION)
        assertSkipped(conversion, "t-zero")
    }

    @Test
    fun accountReferencesResolveByNameIgnoringCaseAndUnknownNamesBecomeTheirOwnAsset() {
        // Accounts table: reference resolves by ID, then name ignoring case; else one ASSET/OTHER account named after it
        val state = FinanceState(transactions = listOf(
            Transaction("t-lower", 400, TransactionType.EXPENSE, "Food", "bank", day(3, 2)),
            Transaction("t-wallet", 300, TransactionType.EXPENSE, "Food", "Wallet X", day(3, 3))
        ))
        val conversion = ledgerConversion(state)
        val food = conversion.named("Food", LedgerAccountClass.EXPENSE)
        assertPostings(conversion, conversion.touching(JournalSourceType.TRANSACTION, conversion.bank()), mapOf(
            conversion.bank() to -400L, food to 400L
        ))
        assertTrue("no separate account for the lowercase reference 'bank', got ${conversion.accounts.map { it.name }}",
            conversion.accounts.none { it.name == "bank" })
        val wallet = conversion.accounts.filter { it.name == "Wallet X" }
        assertEquals("expected one account for the unknown reference, got ${conversion.accounts.map { it.name }}", 1, wallet.size)
        assertEquals("unknown reference class", LedgerAccountClass.ASSET, wallet.single().accountClass)
        assertEquals("unknown reference subtype", LedgerAccountSubtype.OTHER, wallet.single().subtype)
        assertPostings(conversion, conversion.touching(JournalSourceType.TRANSACTION, wallet.single().id), mapOf(
            wallet.single().id to -300L, food to 300L
        ))
    }

    // ---------- opening balances and tracking start ----------

    @Test
    fun balancesFromTrackingStartMatchTodayWhenOlderRecordsExistForAssetAndCreditCard() {
        // Section: Opening transactions and tracking start (asset and credit card with an opening amount owed)
        val main = FinancialAccount("acc-main", "Main", FinancialAccountType.BANK, openingBalanceMinor = 100_000, openingEpochDay = day(6, 1))
        val visa = FinancialAccount("acc-visa", "Visa", FinancialAccountType.CREDIT_CARD, openingBalanceMinor = 30_000, openingEpochDay = day(6, 1))
        val state = FinanceState(
            financialAccounts = listOf(main, visa),
            transactions = listOf(
                Transaction("t-before", 5_000, TransactionType.EXPENSE, "Food", "acc-main", day(5, 20)),
                Transaction("t-after", 20_000, TransactionType.INCOME, "Salary", "acc-main", day(6, 10)),
                Transaction("t-card", 2_000, TransactionType.EXPENSE, "Shopping", "acc-visa", day(6, 5))
            )
        )
        val asOf = LocalDate.of(2026, 6, 30)
        val today = accountBalances(state, asOf)
        val conversion = ledgerConversion(state)
        val mainId = conversion.accountIdForAccount.getValue("acc-main")
        val visaId = conversion.accountIdForAccount.getValue("acc-visa")
        val opening = conversion.named("Opening balances", LedgerAccountClass.EQUITY)

        val mainOpening = conversion.touching(JournalSourceType.OPENING_BALANCE, mainId)
        assertEquals("Main opening date", day(6, 1), mainOpening.moment.epochDay)
        // 100000 minus the -5000 already posted before the tracking start
        assertPostings(conversion, mainOpening, mapOf(mainId to 105_000L, opening to -105_000L))
        assertEquals("Main at tracking start", 100_000L, conversion.postedBalance(mainId, day(6, 1)))
        assertEquals("Main on asOf: expected today's ${today["acc-main"]}", today.getValue("acc-main"), conversion.postedBalance(mainId, asOf.toEpochDay()))

        val visaOpening = conversion.touching(JournalSourceType.OPENING_BALANCE, visaId)
        assertPostings(conversion, visaOpening, mapOf(visaId to -30_000L, opening to 30_000L))
        assertEquals("Visa owed on asOf: expected today's ${today["acc-visa"]}", today.getValue("acc-visa"), -conversion.postedBalance(visaId, asOf.toEpochDay()))
    }

    // ---------- whole-state properties ----------

    @Test
    fun everyTransactionIsBalancedAndPassesValidate() {
        // Acceptance 1 / Errors: every transaction passes JournalDraft.validate(accounts) and MoneyBag.isZero
        val conversion = ledgerConversion(mixedState())
        val accounts = conversion.accounts.associateBy { it.id }
        assertEquals("ledger account IDs must be unique", conversion.accounts.size, accounts.size)
        assertTrue("expected transactions for the mixed state", conversion.transactions.isNotEmpty())
        conversion.transactions.forEach { tx ->
            val failure = runCatching { tx.validate(accounts) }.exceptionOrNull()
            assertEquals("validate failed for '${tx.description}' (${tx.sourceType}): ${failure?.message}", null, failure)
            assertTrue("postings of '${tx.description}' do not sum to zero: ${tx.postings.map { it.amount.minor }}",
                MoneyBag.of(tx.postings.map { it.amount }).isZero())
        }
    }

    @Test
    fun aRealisticMixedStateMatchesTodayBalancesExactly() {
        // Acceptance 2: compareWithCurrentBalances is empty for a state covering every record kind
        val state = mixedState()
        val conversion = ledgerConversion(state)
        val differences = compareWithCurrentBalances(state, conversion, LocalDate.of(2026, 12, 31))
        assertEquals("expected no differences, got $differences", emptyList<BalanceDifference>(), differences)
    }

    @Test
    fun anOverpaidLoanIsReportedAsADifferenceNotHidden() {
        // Known differences: loanOutstandingPrincipal stops at 0; postings show the true amount; compare lists it
        val state = FinanceState(
            loans = listOf(Loan("l-over", "Bank Co", LoanDirection.BORROWED, 10_000, "Bank", day(3, 1))),
            loanPayments = listOf(LoanPayment("lp-over", "l-over", 12_000, 12_000, 0, "Bank", day(4, 1)))
        )
        val conversion = ledgerConversion(state)
        val differences = compareWithCurrentBalances(state, conversion, LocalDate.of(2026, 12, 31))
        assertEquals("expected exactly one difference (the loan), got $differences", 1, differences.size)
        assertEquals("expected today's outstanding 0 for the overpaid loan, got $differences", 0L, differences.single().expectedMinor)
        // BORROWED is compared as amount owed (-postedBalance): -10000 + 12000 = +2000 posted, so -2000 owed
        assertEquals("expected posted owed -2000 for the overpaid loan, got $differences", -2_000L, differences.single().postedMinor)
    }

    @Test
    fun twoConversionsOfTheSameStateAreEqualIncludingEveryId() {
        // Acceptance 4: deterministic output
        val state = mixedState()
        assertEquals("two conversions of the same state differ", ledgerConversion(state), ledgerConversion(state))
    }

    @Test
    fun aDefaultStateWithNoRecordsConvertsWithoutError() {
        // Errors: never throws for a state the app can load; opening transactions with amount 0 are omitted
        val state = FinanceState()
        val conversion = ledgerConversion(state)
        assertEquals("book type", LedgerBookType.PERSONAL, conversion.book.type)
        assertEquals("every default account maps to a ledger account", state.financialAccounts.map { it.id }.toSet(), conversion.accountIdForAccount.keys)
        assertEquals("expected no transactions, got ${conversion.transactions.map { it.description }}", emptyList<JournalDraft>(), conversion.transactions)
        assertEquals("expected nothing skipped, got ${conversion.skipped}", emptyList<SkippedRecord>(), conversion.skipped)
        assertEquals("expected no differences", emptyList<BalanceDifference>(), compareWithCurrentBalances(state, conversion, LocalDate.of(2026, 12, 31)))
    }

    // ---------- review additions ----------

    @Test
    fun aGroupEntryWithNoParticipantsPaidByTheOwnerChargesTheWholeAmountToTheCategory() {
        // Row: SharedExpense with empty participants, paid by the owner -> A -a; category +a
        val group = FriendGroup("g-trip", "Trip", listOf("You", "Ana"), expenses = listOf(
            SharedExpense("se-solo", "Solo snack", 800, "You", emptyList(), day(4, 5), category = "Food", account = "Bank")
        ))
        val conversion = ledgerConversion(FinanceState(groups = listOf(group)))
        assertPostings(conversion, conversion.only(JournalSourceType.GROUP_ENTRY), mapOf(
            conversion.bank() to -800L,
            conversion.named("Food", LedgerAccountClass.EXPENSE) to 800L
        ))
    }

    @Test
    fun aGroupEntryTheOwnerNeitherPaidNorSharesIsSkipped() {
        // Row: SharedExpense where the owner neither paid nor shares -> no transaction; skipped
        val group = FriendGroup("g-trip", "Trip", listOf("You", "Ana", "Ben"), expenses = listOf(
            SharedExpense("se-others", "Their lunch", 400, "Ana", listOf("Ana", "Ben"), day(4, 4), category = "Food", account = "Bank")
        ))
        val conversion = ledgerConversion(FinanceState(groups = listOf(group)))
        assertNoTransactions(conversion, JournalSourceType.GROUP_ENTRY)
        assertSkipped(conversion, "se-others")
    }

    @Test
    fun aRepaymentReceivedOnALentLoanReducesTheReceivableAndCreditsInterestReceived() {
        // Row: LoanPayment LENT -> loan -p; "Interest received" -(m - p); A +m
        val state = FinanceState(
            loans = listOf(Loan("l-lent", "Sam", LoanDirection.LENT, 50_000, "Bank", day(2, 10))),
            loanPayments = listOf(LoanPayment("lp-lent", "l-lent", 5_500, 5_000, 500, "Bank", day(3, 20)))
        )
        val conversion = ledgerConversion(state)
        assertPostings(conversion, conversion.only(JournalSourceType.LOAN_PAYMENT), mapOf(
            conversion.accountIdForLoan.getValue("l-lent") to -5_000L,
            conversion.named("Interest received", LedgerAccountClass.INCOME) to -500L,
            conversion.bank() to 5_500L
        ))
    }

    @Test
    fun aLentLoanPaidPartlyInCashPutsTheRestAgainstOpeningBalances() {
        // Row: Loan start, LENT -> loan +P; A +C (C negative); remainder to "Opening balances"
        val loan = Loan("l-lent", "Sam", LoanDirection.LENT, 50_000, "Bank", day(2, 10), initialAccountChangeMinor = -20_000)
        val conversion = ledgerConversion(FinanceState(loans = listOf(loan)))
        assertPostings(conversion, conversion.only(JournalSourceType.LOAN_ORIGINATION), mapOf(
            conversion.accountIdForLoan.getValue("l-lent") to 50_000L,
            conversion.bank() to -20_000L,
            conversion.named("Opening balances", LedgerAccountClass.EQUITY) to -30_000L
        ))
    }

    @Test
    fun aCapitalReturnReleasesBasisAndBooksTheExcessAsGain() {
        // Row: CAPITAL_RETURN a, basis b -> personal account +a; cost -b; "Investment gains and losses" -(a - b)
        val state = FinanceState(
            investments = listOf(Investment("inv-index", "Index fund", InvestmentKind.PASSIVE, startEpochDay = day(5, 1))),
            investmentEntries = listOf(InvestmentEntry("ie-return", "inv-index", InvestmentEntryType.CAPITAL_RETURN, 7_000, "Return",
                personalAccountId = DEFAULT_BANK_ACCOUNT_ID, basisMinor = 6_000, epochDay = day(6, 3)))
        )
        val conversion = ledgerConversion(state)
        assertPostings(conversion, conversion.only(JournalSourceType.INVESTMENT), mapOf(
            conversion.bank() to 7_000L,
            conversion.accountIdForInvestment.getValue("inv-index") to -6_000L,
            conversion.named("Investment gains and losses", LedgerAccountClass.INCOME) to -1_000L
        ))
    }

    @Test
    fun anOwnerSalaryIsIncomeToTheAccountNotADividend() {
        // Row: OWNER_SALARY a -> personal account +a; "Owner salary" -a
        val state = FinanceState(
            investments = listOf(Investment("inv-cafe", "Cafe", InvestmentKind.STARTUP, startEpochDay = day(5, 1))),
            investmentEntries = listOf(InvestmentEntry("ie-salary", "inv-cafe", InvestmentEntryType.OWNER_SALARY, 2_500, "Salary",
                personalAccountId = DEFAULT_BANK_ACCOUNT_ID, investmentAccountId = "ia-cafe-bank", epochDay = day(6, 5)))
        )
        val conversion = ledgerConversion(state)
        assertPostings(conversion, conversion.only(JournalSourceType.INVESTMENT), mapOf(
            conversion.bank() to 2_500L,
            conversion.named("Owner salary", LedgerAccountClass.INCOME) to -2_500L
        ))
    }

    @Test
    fun anOpeningWithoutADateIsPostedOnTheEarliestRecordDateOfTheState() {
        // Opening transactions: date = openingEpochDay, or when null the earliest date of any record in the state
        val accounts = FinanceState.defaultFinancialAccounts.map {
            if (it.id == DEFAULT_BANK_ACCOUNT_ID) it.copy(openingBalanceMinor = 5_000, openingEpochDay = null) else it
        }
        val state = FinanceState(
            financialAccounts = accounts,
            transactions = listOf(
                Transaction("t-bank", 1_000, TransactionType.EXPENSE, "Food", "Bank", day(3, 10)),
                Transaction("t-cash", 200, TransactionType.EXPENSE, "Food", "Cash", day(3, 5))
            )
        )
        val conversion = ledgerConversion(state)
        val opening = conversion.touching(JournalSourceType.OPENING_BALANCE, conversion.bank())
        assertEquals("opening date: expected the earliest record date (5 Mar), got ${LocalDate.ofEpochDay(opening.moment.epochDay)}",
            day(3, 5), opening.moment.epochDay)
        assertPostings(conversion, opening, mapOf(
            conversion.bank() to 5_000L,
            conversion.named("Opening balances", LedgerAccountClass.EQUITY) to -5_000L
        ))
    }

    @Test
    fun aLentLoanReconciliationMovesTheReceivableToExactlyTheReconciledBalance() {
        // Row: Loan reconciliation (LENT) -> ADJUSTMENT on reconciledEpochDay; receivable to exactly +R
        val state = FinanceState(
            loans = listOf(Loan("l-lent", "Sam", LoanDirection.LENT, 50_000, "Bank", day(2, 1),
                reconciledBalanceMinor = 35_000, reconciledEpochDay = day(4, 1))),
            loanPayments = listOf(LoanPayment("lp-lent", "l-lent", 10_000, 10_000, 0, "Bank", day(3, 1)))
        )
        val conversion = ledgerConversion(state)
        val loanAccount = conversion.accountIdForLoan.getValue("l-lent")
        val tx = conversion.only(JournalSourceType.ADJUSTMENT)
        assertEquals("adjustment date: expected reconciledEpochDay", day(4, 1), tx.moment.epochDay)
        // Posted before: +50000 - 10000 = 40000; reconciled 35000 -> loan -5000
        assertPostings(conversion, tx, mapOf(
            loanAccount to -5_000L,
            conversion.named("Opening balances", LedgerAccountClass.EQUITY) to 5_000L
        ))
        assertEquals("receivable at end of reconciliation day", 35_000L, conversion.postedBalance(loanAccount, day(4, 1)))
    }

    @Test
    fun theOwnerIsIdentifiedByUserIdEvenWhenTheCachedPayerNameIsStale() {
        // Shares: owner identified by paidByUserId against the owner's memberAccounts userId
        val group = FriendGroup(
            "g-flat", "Flat", listOf("You", "Ana"),
            memberAccounts = listOf(GroupMemberAccount("u-you", "you", "You"), GroupMemberAccount("u-ana", "ana", "Ana")),
            expenses = listOf(SharedExpense("se-rent", "Rent", 1_000, "Old name", listOf("You", "Ana"), day(4, 1),
                category = "Housing", account = "Bank", paidByUserId = "u-you", participantUserIds = listOf("u-you", "u-ana")))
        )
        val conversion = ledgerConversion(FinanceState(groups = listOf(group)))
        assertPostings(conversion, conversion.only(JournalSourceType.GROUP_ENTRY), mapOf(
            conversion.bank() to -1_000L,
            conversion.named("Housing", LedgerAccountClass.EXPENSE) to 500L,
            conversion.accountIdsForGroup.getValue("g-flat").getValue("Ana") to 500L
        ))
    }

    @Test
    fun renamingAMemberKeepsTheirCounterpartyLedgerAccountId() {
        // Decision: counterparty account IDs are keyed on the member's userId when known
        fun stateWith(anaName: String) = FinanceState(groups = listOf(FriendGroup(
            "g-flat", "Flat", listOf("You", anaName),
            memberAccounts = listOf(GroupMemberAccount("u-you", "you", "You"), GroupMemberAccount("u-ana", "ana", anaName)),
            expenses = listOf(SharedExpense("se-rent", "Rent", 1_000, "You", listOf("You", "Ana"), day(4, 1),
                category = "Housing", account = "Bank", paidByUserId = "u-you", participantUserIds = listOf("u-you", "u-ana")))
        )))
        val before = ledgerConversion(stateWith("Ana")).accountIdsForGroup.getValue("g-flat")
        val after = ledgerConversion(stateWith("Anna")).accountIdsForGroup.getValue("g-flat")
        assertEquals("counterparty ID after rename: expected ${before["Ana"]}, got $after", before.getValue("Ana"), after["Anna"])
    }

    @Test
    fun aSecondLoanWithTheSameIdIsSkippedAsADuplicate() {
        // Decision: each dropped duplicate record ID -> SkippedRecord(rawId, "duplicate record ID"); the first wins
        val state = duplicateLoanState()
        val conversion = ledgerConversion(state)
        assertEquals("expected one LOAN_ORIGINATION (first wins), got ${conversion.transactions.filter { it.sourceType == JournalSourceType.LOAN_ORIGINATION }.size}",
            1, conversion.transactions.count { it.sourceType == JournalSourceType.LOAN_ORIGINATION })
        assertTrue("expected SkippedRecord(dup, duplicate record ID), got ${conversion.skipped}",
            conversion.skipped.contains(SkippedRecord("dup", "duplicate record ID")))
    }

    @Test
    fun anAccountCreatedForAnUnknownReferenceIsComparedWithTodaysBalance() {
        // Decision: compareWithCurrentBalances also compares accounts created for unknown references
        val state = duplicateLoanState()
        val differences = compareWithCurrentBalances(state, ledgerConversion(state), LocalDate.of(2026, 12, 31))
        // Today's accountBalances applies both loans to "Wallet X" (2000); postings carry only the first (1000)
        assertTrue("expected a Wallet X difference of expected 2000 / posted 1000, got $differences",
            differences.any { it.expectedMinor == 2_000L && it.postedMinor == 1_000L })
    }

    @Test
    fun anInvalidCurrencyGivesNoTransactionsAndOneSkippedCurrencyRecord() {
        // Decision: invalid currencyCode -> no transactions, one SkippedRecord with recordId "currency"; never throws
        val state = FinanceState(currencyCode = "XAU", transactions = listOf(
            Transaction("t-food", 1_250, TransactionType.EXPENSE, "Food", "Bank", day(3, 2))
        ))
        val conversion = ledgerConversion(state)
        assertEquals("expected no transactions, got ${conversion.transactions.map { it.description }}", 0, conversion.transactions.size)
        assertEquals("expected exactly one skipped record, got ${conversion.skipped}", 1, conversion.skipped.size)
        assertEquals("skipped record ID", "currency", conversion.skipped.single().recordId)
    }

    @Test
    fun aReconciliationDatedBeforeTheLoanStartStillEndsAtTodaysOutstandingPrincipal() {
        // Decision: reconciliation before the start is posted on the start day; balance after equals loanOutstandingPrincipal
        val loan = Loan("l-early", "Bank Co", LoanDirection.BORROWED, 1_000, "Bank", day(4, 10),
            reconciledBalanceMinor = 800, reconciledEpochDay = day(4, 1))
        val state = FinanceState(
            loans = listOf(loan),
            loanPayments = listOf(LoanPayment("lp-early", "l-early", 100, 100, 0, "Bank", day(4, 5)))
        )
        val conversion = ledgerConversion(state)
        val adjustment = conversion.only(JournalSourceType.ADJUSTMENT)
        assertEquals("adjustment date: expected the loan start", day(4, 10), adjustment.moment.epochDay)
        val owed = -conversion.postedBalance(conversion.accountIdForLoan.getValue("l-early"))
        assertEquals("posted owed: expected loanOutstandingPrincipal 700", loanOutstandingPrincipal(loan, state), owed)
        assertEquals("posted owed", 700L, owed)
    }

    @Test
    fun anEntryForAMissingInvestmentKeepsItsCashEffectAndIsListedAsSkipped() {
        // Decision: missing investment -> personal cash effect kept against "Opening balances"; also in skipped
        val state = FinanceState(investmentEntries = listOf(
            InvestmentEntry("ie-orphan", "inv-gone", InvestmentEntryType.DIVIDEND, 700, "Dividend",
                personalAccountId = DEFAULT_BANK_ACCOUNT_ID, epochDay = day(5, 3))
        ))
        val conversion = ledgerConversion(state)
        assertPostings(conversion, conversion.only(JournalSourceType.INVESTMENT), mapOf(
            conversion.bank() to 700L,
            conversion.named("Opening balances", LedgerAccountClass.EQUITY) to -700L
        ))
        assertSkipped(conversion, "ie-orphan")
    }

    @Test
    fun onOneDayTheOpeningComesFirstAndTheAdjustmentLast() {
        // Decision: ordered by day; OPENING_BALANCE first and ADJUSTMENT last within a day
        val accounts = FinanceState.defaultFinancialAccounts.map {
            if (it.id == DEFAULT_BANK_ACCOUNT_ID) it.copy(openingBalanceMinor = 1_000, openingEpochDay = day(4, 1)) else it
        }
        val state = FinanceState(
            financialAccounts = accounts,
            loans = listOf(Loan("l-rec", "Bank Co", LoanDirection.BORROWED, 100_000, "Cash", day(2, 1),
                reconciledBalanceMinor = 85_000, reconciledEpochDay = day(4, 1))),
            loanPayments = listOf(LoanPayment("lp-same", "l-rec", 10_000, 10_000, 0, "Bank", day(4, 1)))
        )
        val conversion = ledgerConversion(state)
        val days = conversion.transactions.map { it.moment.epochDay }
        assertEquals("transactions must be ordered by day, got $days", days.sorted(), days)
        val sameDay = conversion.transactions.filter { it.moment.epochDay == day(4, 1) }.map { it.sourceType }
        assertEquals("order on 1 Apr",
            listOf(JournalSourceType.OPENING_BALANCE, JournalSourceType.LOAN_PAYMENT, JournalSourceType.ADJUSTMENT), sameDay)
    }

    @Test
    fun shufflingEveryRecordListChangesNoIdAndNoPosting() {
        // Acceptance 4 (determinism) under a different record order
        val state = mixedState()
        val random = java.util.Random(42)
        val shuffled = state.copy(
            financialAccounts = state.financialAccounts.shuffled(random),
            transactions = state.transactions.shuffled(random),
            transfers = state.transfers.shuffled(random),
            groups = state.groups.map { group ->
                group.copy(
                    members = group.members.shuffled(random),
                    expenses = group.expenses.shuffled(random),
                    settlements = group.settlements.shuffled(random)
                )
            }.shuffled(random),
            loans = state.loans.shuffled(random),
            loanPayments = state.loanPayments.shuffled(random),
            investments = state.investments.shuffled(random),
            investmentEntries = state.investmentEntries.shuffled(random)
        )
        val a = ledgerConversion(state)
        val b = ledgerConversion(shuffled)
        assertEquals("account IDs differ after shuffling", a.accounts.map { it.id }.toSet(), b.accounts.map { it.id }.toSet())
        assertEquals("transaction IDs differ after shuffling", a.transactions.map { it.id }.toSet(), b.transactions.map { it.id }.toSet())
        val bById = b.transactions.associateBy { it.id }
        a.transactions.forEach { tx ->
            assertEquals("postings of '${tx.description}' differ after shuffling",
                tx.postings.toSet(), bById.getValue(tx.id).postings.toSet())
        }
    }

    @Test
    fun blankAndOverlongNamesDoNotBreakTheConversion() {
        // Errors: never throws for a loadable state; every transaction still passes validate
        val long = "N".repeat(300)
        val state = FinanceState(
            financialAccounts = listOf(
                FinancialAccount("acc-blank", "", FinancialAccountType.BANK, openingBalanceMinor = 1_000, openingEpochDay = day(3, 1)),
                FinancialAccount("acc-long", long, FinancialAccountType.OTHER)
            ),
            transactions = listOf(
                Transaction("t-blank", 100, TransactionType.EXPENSE, "", "acc-blank", day(3, 2), note = ""),
                Transaction("t-long", 200, TransactionType.INCOME, long, "acc-long", day(3, 3), note = long),
                Transaction("t-unknown", 300, TransactionType.EXPENSE, "Food", long, day(3, 4))
            ),
            groups = listOf(FriendGroup(long, long, listOf("You", long, ""), expenses = listOf(
                SharedExpense("se-long", long, 900, "You", listOf("You", long, ""), day(3, 5), note = long, category = long, account = "acc-blank")
            ))),
            loans = listOf(
                Loan("l-blank", "", LoanDirection.BORROWED, 1_000, "acc-blank", day(3, 6), note = long),
                Loan("l-long", long, LoanDirection.LENT, 1_000, "acc-long", day(3, 7))
            ),
            investments = listOf(Investment("inv-blank", "", InvestmentKind.PASSIVE, startEpochDay = day(3, 8))),
            investmentEntries = listOf(InvestmentEntry("ie-blank", "inv-blank", InvestmentEntryType.CONTRIBUTION, 500, "",
                personalAccountId = "acc-long", epochDay = day(3, 8), note = long))
        )
        val conversion = ledgerConversion(state)
        val accounts = conversion.accounts.associateBy { it.id }
        assertTrue("expected transactions for the odd-names state", conversion.transactions.isNotEmpty())
        conversion.transactions.forEach { tx ->
            val failure = runCatching { tx.validate(accounts) }.exceptionOrNull()
            assertEquals("validate failed for '${tx.description}' (${tx.sourceType}): ${failure?.message}", null, failure)
        }
    }

    // ---------- slice owner additions (coordinator round 3) ----------

    @Test
    fun anAssetAccountNoRuleCoversIsReportedByTheSafetyNet() {
        // compare safety net. No FinanceState creates such an account, so the conversion is extended by hand.
        val state = FinanceState()
        val base = ledgerConversion(state)
        val stray = LedgerAccount(CanonicalId("11111111-1111-4111-8111-111111111111"), base.book.id, "OTHER.STRAY",
            "Stray", LedgerAccountClass.ASSET, LedgerAccountSubtype.OTHER, eur)
        val equity = LedgerAccount(CanonicalId("22222222-2222-4222-8222-222222222222"), base.book.id, "OPENING_EQUITY.STRAY",
            "Stray equity", LedgerAccountClass.EQUITY, LedgerAccountSubtype.OPENING_EQUITY, eur)
        val tx = JournalDraft(
            CanonicalId("33333333-3333-4333-8333-333333333333"), base.book.id, BusinessMoment(day(3, 1), null, 0L, "UTC"),
            "Stray", JournalSourceType.ADJUSTMENT, CanonicalId("44444444-4444-4444-8444-444444444444"),
            listOf(
                JournalPostingDraft(CanonicalId("55555555-5555-4555-8555-555555555555"), stray.id, Money(250, eur)),
                JournalPostingDraft(CanonicalId("66666666-6666-4666-8666-666666666666"), equity.id, Money(-250, eur))
            )
        )
        val conversion = base.copy(accounts = base.accounts + stray + equity, transactions = listOf(tx))
        val differences = compareWithCurrentBalances(state, conversion, LocalDate.of(2026, 12, 31))
        assertEquals("expected only the stray asset account, got $differences", 1, differences.size)
        assertEquals("expected 0 for an account no rule covers", 0L, differences.single().expectedMinor)
        assertEquals("posted stray balance", 250L, differences.single().postedMinor)
    }

    @Test
    fun twoMembersWithTheSameDisplayNameKeepSeparateAccountsAndTheGroupComparesEqual() {
        // Stable counterparty IDs keyed on user ID; the group map keeps both accounts
        val group = FriendGroup("g-same", "Same", listOf("You", "Ana"),
            memberAccounts = listOf(
                GroupMemberAccount("u-you", "you", "You"),
                GroupMemberAccount("u-ana-1", "ana1", "Ana"),
                GroupMemberAccount("u-ana-2", "ana2", "Ana")
            ),
            expenses = listOf(
                SharedExpense("se-1", "Lunch", 1_000, "You", listOf("You", "Ana"), day(4, 1), category = "Food", account = "Bank",
                    paidByUserId = "u-you", participantUserIds = listOf("u-you", "u-ana-1")),
                SharedExpense("se-2", "Taxi", 600, "Ana", listOf("You", "Ana"), day(4, 2), category = "Transport", account = "Bank",
                    paidByUserId = "u-ana-2", participantUserIds = listOf("u-you", "u-ana-2"))
            )
        )
        val state = FinanceState(groups = listOf(group))
        val conversion = ledgerConversion(state)
        val members = conversion.accountIdsForGroup.getValue("g-same")
        assertEquals("expected two separate counterparty accounts, got $members", 2, members.values.toSet().size)
        assertEquals("expected no differences", emptyList<BalanceDifference>(),
            compareWithCurrentBalances(state, conversion, LocalDate.of(2026, 12, 31)))
    }

    @Test
    fun aCategoryWhoseUuidEqualsAnAccountUuidGetsADifferentLedgerId() {
        // Two ledger accounts never share an ID, even when a category reuses an account's UUID
        val shared = "77777777-7777-4777-8777-777777777777"
        val state = FinanceState(
            financialAccounts = listOf(FinancialAccount(shared, "Main", FinancialAccountType.BANK)),
            categories = listOf(LedgerCategory(shared, "Food", TransactionType.EXPENSE)),
            transactions = listOf(Transaction("t-food", 500, TransactionType.EXPENSE, "Food", shared, day(3, 2)))
        )
        val conversion = ledgerConversion(state)
        val main = conversion.accountIdForAccount.getValue(shared)
        val food = conversion.named("Food", LedgerAccountClass.EXPENSE)
        assertEquals("the account keeps its UUID", CanonicalId(shared), main)
        assertTrue("the category must get another ID", food != main)
        assertEquals("ledger account IDs must be unique", conversion.accounts.size, conversion.accounts.map { it.id }.toSet().size)
        assertPostings(conversion, conversion.only(JournalSourceType.TRANSACTION), mapOf(main to -500L, food to 500L))
    }

    @Test
    fun theMixedStateSkipsExactlyTheExpectedRecords() {
        val conversion = ledgerConversion(mixedState())
        assertEquals("skipped list", listOf(
            SkippedRecord("t-zero", "all postings are zero"),
            SkippedRecord("se-others", "the owner neither paid nor shares this entry"),
            SkippedRecord("st-others", "settlement between two other members"),
            SkippedRecord("lp-orphan", "loan l-gone does not exist"),
            SkippedRecord("ie-rent", "business book")
        ), conversion.skipped)
    }

    @Test
    fun theOddNamesStateComparesEqualToToday() {
        // Same state as blankAndOverlongNamesDoNotBreakTheConversion
        val long = "N".repeat(300)
        val state = FinanceState(
            financialAccounts = listOf(
                FinancialAccount("acc-blank", "", FinancialAccountType.BANK, openingBalanceMinor = 1_000, openingEpochDay = day(3, 1)),
                FinancialAccount("acc-long", long, FinancialAccountType.OTHER)
            ),
            transactions = listOf(
                Transaction("t-blank", 100, TransactionType.EXPENSE, "", "acc-blank", day(3, 2), note = ""),
                Transaction("t-long", 200, TransactionType.INCOME, long, "acc-long", day(3, 3), note = long),
                Transaction("t-unknown", 300, TransactionType.EXPENSE, "Food", long, day(3, 4))
            ),
            groups = listOf(FriendGroup(long, long, listOf("You", long, ""), expenses = listOf(
                SharedExpense("se-long", long, 900, "You", listOf("You", long, ""), day(3, 5), note = long, category = long, account = "acc-blank")
            ))),
            loans = listOf(
                Loan("l-blank", "", LoanDirection.BORROWED, 1_000, "acc-blank", day(3, 6), note = long),
                Loan("l-long", long, LoanDirection.LENT, 1_000, "acc-long", day(3, 7))
            ),
            investments = listOf(Investment("inv-blank", "", InvestmentKind.PASSIVE, startEpochDay = day(3, 8))),
            investmentEntries = listOf(InvestmentEntry("ie-blank", "inv-blank", InvestmentEntryType.CONTRIBUTION, 500, "",
                personalAccountId = "acc-long", epochDay = day(3, 8), note = long))
        )
        val conversion = ledgerConversion(state)
        assertEquals("expected no differences", emptyList<BalanceDifference>(),
            compareWithCurrentBalances(state, conversion, LocalDate.of(2026, 12, 31)))
    }

    @Test
    fun futureDatedLoanPaymentAndGroupEntryCompareEqualAsOfAnEarlierDate() {
        // Accounts use asOf; loans and groups use today's undated rules
        val state = FinanceState(
            loans = listOf(Loan("l-cash", "Bank Co", LoanDirection.BORROWED, 100_000, "Bank", day(3, 1))),
            loanPayments = listOf(LoanPayment("lp-future", "l-cash", 12_000, 10_000, 2_000, "Bank", day(7, 1))),
            groups = listOf(FriendGroup("g-trip", "Trip", listOf("You", "Ana"), expenses = listOf(
                SharedExpense("se-future", "Dinner", 1_000, "You", listOf("You", "Ana"), day(7, 2), category = "Food", account = "Bank")
            )))
        )
        val conversion = ledgerConversion(state)
        assertEquals("expected no differences", emptyList<BalanceDifference>(),
            compareWithCurrentBalances(state, conversion, LocalDate.of(2026, 6, 30)))
    }

    @Test
    fun anInvalidZoneIdGivesNoTransactionsAndOneSkippedZoneIdRecord() {
        val state = FinanceState(transactions = listOf(
            Transaction("t-food", 1_250, TransactionType.EXPENSE, "Food", "Bank", day(3, 2))
        ))
        val conversion = ledgerConversion(state, zoneId = "")
        assertEquals("expected no transactions", emptyList<JournalDraft>(), conversion.transactions)
        assertEquals("expected one skipped record, got ${conversion.skipped}", listOf("zoneId"), conversion.skipped.map { it.recordId })
        assertTrue("expected a reason", conversion.skipped.single().reason.isNotBlank())
    }

    // ---------- fixtures and helpers ----------

    /** Two loans with the same ID on an unknown account; today's rules apply both, the conversion keeps the first. */
    private fun duplicateLoanState() = FinanceState(loans = listOf(
        Loan("dup", "First lender", LoanDirection.BORROWED, 1_000, "Wallet X", day(3, 1)),
        Loan("dup", "Second lender", LoanDirection.BORROWED, 1_000, "Wallet X", day(3, 2))
    ))

    private val eur = CurrencyUnit.ledger("EUR")

    private fun day(month: Int, dayOfMonth: Int): Long = LocalDate.of(2026, month, dayOfMonth).toEpochDay()

    private fun LedgerConversion.bank(): CanonicalId = accountIdForAccount.getValue(DEFAULT_BANK_ACCOUNT_ID)

    private fun LedgerConversion.named(name: String, accountClass: LedgerAccountClass): CanonicalId {
        val matches = accounts.filter { it.name == name && it.accountClass == accountClass }
        assertEquals("expected one $accountClass account named '$name', got ${accounts.map { "${it.name}/${it.accountClass}" }}", 1, matches.size)
        return matches.single().id
    }

    private fun LedgerConversion.only(type: JournalSourceType): JournalDraft {
        val matches = transactions.filter { it.sourceType == type }
        assertEquals("expected exactly one $type transaction, got ${matches.map { it.description }}", 1, matches.size)
        return matches.single()
    }

    private fun LedgerConversion.touching(type: JournalSourceType, accountId: CanonicalId): JournalDraft {
        val matches = transactions.filter { tx -> tx.sourceType == type && tx.postings.any { it.accountId == accountId } }
        assertEquals("expected exactly one $type transaction touching ${nameOf(accountId)}, got ${matches.map { it.description }}", 1, matches.size)
        return matches.single()
    }

    private fun LedgerConversion.nameOf(id: CanonicalId): String = accounts.firstOrNull { it.id == id }?.name ?: "<missing $id>"

    private fun assertPostings(conversion: LedgerConversion, tx: JournalDraft, expected: Map<CanonicalId, Long>) {
        val actual = tx.postings.groupBy { it.accountId }.mapValues { (_, postings) -> postings.sumOf { it.amount.minor } }
        fun show(map: Map<CanonicalId, Long>) = map.entries.joinToString { "${conversion.nameOf(it.key)}=${it.value}" }
        assertEquals("postings of '${tx.description}': expected {${show(expected)}}, got {${show(actual)}}", expected, actual)
        assertEquals("expected one posting per account in '${tx.description}', got ${tx.postings.size} postings", expected.size, tx.postings.size)
        tx.postings.forEach { assertEquals("posting currency in '${tx.description}'", eur, it.amount.currency) }
    }

    private fun assertNoTransactions(conversion: LedgerConversion, type: JournalSourceType) {
        val found = conversion.transactions.filter { it.sourceType == type }
        assertEquals("expected no $type transaction, got ${found.map { it.description }}", 0, found.size)
    }

    private fun assertSkipped(conversion: LedgerConversion, recordId: String) {
        val found = conversion.skipped.filter { it.recordId == recordId }
        assertEquals("expected $recordId in skipped once, got ${conversion.skipped}", 1, found.size)
        assertTrue("expected a reason for skipping $recordId", found.single().reason.isNotBlank())
    }

    /** Every record kind the contract converts, plus each skip case. Tracking for Bank starts on 1 Feb. */
    private fun mixedState(): FinanceState = mixedLedgerState()
}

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
