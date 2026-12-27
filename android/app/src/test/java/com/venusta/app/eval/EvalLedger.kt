package com.venusta.app.eval

import com.venusta.app.assistant.AssistantEntryDraft
import com.venusta.app.assistant.AssistantEntryKind
import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.DEFAULT_CASH_ACCOUNT_ID
import com.venusta.app.data.DEFAULT_SAVINGS_ACCOUNT_ID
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
import com.venusta.app.data.ScheduledPayment
import com.venusta.app.data.SharedExpense
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionType
import java.time.LocalDate

/**
 * A fixed, made-up ledger for the assistant eval. It never touches a real ledger.
 * "Today" is 15 December 2026, so this month and last month both have entries.
 */
object EvalLedger {
    val today: LocalDate = LocalDate.of(2026, 12, 15)

    private const val VISA = "eval-visa"
    private fun day(month: Int, dayOfMonth: Int) = LocalDate.of(2026, month, dayOfMonth).toEpochDay()
    private fun tx(id: String, euros: Double, type: TransactionType, category: String, account: String, month: Int, d: Int, note: String = "") =
        Transaction(id, Math.round(euros * 100), type, category, account, day(month, d), note)

    val state = FinanceState(
        ownerName = "Robin",
        currencyCode = "EUR",
        financialAccounts = listOf(
            FinancialAccount(DEFAULT_BANK_ACCOUNT_ID, "Bank", FinancialAccountType.BANK, openingBalanceMinor = 200_000),
            FinancialAccount(DEFAULT_CASH_ACCOUNT_ID, "Cash", FinancialAccountType.CASH, openingBalanceMinor = 15_000),
            FinancialAccount(VISA, "Visa", FinancialAccountType.CREDIT_CARD),
            FinancialAccount(DEFAULT_SAVINGS_ACCOUNT_ID, "Savings", FinancialAccountType.SAVINGS, openingBalanceMinor = 500_000)
        ),
        transactions = listOf(
            tx("n1", 2500.0, TransactionType.INCOME, "Salary", DEFAULT_BANK_ACCOUNT_ID, 11, 1),
            tx("n2", 900.0, TransactionType.EXPENSE, "Housing", DEFAULT_BANK_ACCOUNT_ID, 11, 3, "Rent"),
            tx("n3", 210.0, TransactionType.EXPENSE, "Food", DEFAULT_BANK_ACCOUNT_ID, 11, 10, "Groceries"),
            tx("n4", 60.0, TransactionType.EXPENSE, "Transport", DEFAULT_CASH_ACCOUNT_ID, 11, 12, "Bus pass"),
            tx("d1", 2500.0, TransactionType.INCOME, "Salary", DEFAULT_BANK_ACCOUNT_ID, 12, 1),
            tx("d2", 900.0, TransactionType.EXPENSE, "Housing", DEFAULT_BANK_ACCOUNT_ID, 12, 2, "Rent"),
            tx("d3", 15.99, TransactionType.EXPENSE, "Bills", DEFAULT_BANK_ACCOUNT_ID, 12, 5, "Netflix"),
            tx("d4", 85.40, TransactionType.EXPENSE, "Food", VISA, 12, 6, "Groceries"),
            tx("d5", 32.0, TransactionType.EXPENSE, "Food", DEFAULT_CASH_ACCOUNT_ID, 12, 10, "Lunch"),
            tx("d6", 120.0, TransactionType.EXPENSE, "Shopping", VISA, 12, 12, "Shoes")
        ),
        loans = listOf(
            Loan("loan-a", "A", LoanDirection.BORROWED, 40_000, DEFAULT_BANK_ACCOUNT_ID, day(11, 20),
                dueDay = 20, firstDueEpochDay = LocalDate.of(2027, 5, 20).toEpochDay()),
            Loan("loan-sam", "Sam", LoanDirection.LENT, 5_000, DEFAULT_CASH_ACCOUNT_ID, day(12, 1),
                dueDay = 1, firstDueEpochDay = LocalDate.of(2027, 1, 1).toEpochDay())
        ),
        investments = listOf(Investment("inv-index", "Index fund", InvestmentKind.PASSIVE, startEpochDay = day(6, 1))),
        investmentEntries = listOf(
            InvestmentEntry("ie1", "inv-index", InvestmentEntryType.CONTRIBUTION, 100_000, "Contribution",
                personalAccountId = DEFAULT_BANK_ACCOUNT_ID, epochDay = day(6, 1))
        ),
        groups = listOf(FriendGroup("grp-flat", "Flatmates", listOf("You", "Alex"))),
        scheduledPayments = listOf(
            ScheduledPayment("sch-netflix", "Netflix", 1_599, "Bills", DEFAULT_BANK_ACCOUNT_ID, day(1, 5), lastCompletedDueEpochDay = day(12, 5))
        )
    )

    /**
     * [state] after the user taps Save on [drafts]. The eval saves only expense and income cards.
     * A card of another kind is a wrong answer in a save turn, and that turn already fails.
     */
    fun save(state: FinanceState, drafts: List<AssistantEntryDraft>): FinanceState = state.copy(
        transactions = state.transactions + drafts.filter {
            it.kind == AssistantEntryKind.EXPENSE || it.kind == AssistantEntryKind.INCOME
        }.mapIndexed { index, draft ->
            Transaction("saved-${state.transactions.size + index}", draft.amountMinor, draft.type, draft.category, draft.accountId,
                draft.date.toEpochDay(), draft.note)
        }
    )

    /**
     * Accounts in euros and in rupees, so every total has two amounts that must not be mixed up. EUR 20.00 of the food is a
     * share of a group expense: it was spent, but it left no account, so the money that went out is not the spending.
     */
    val twoCurrencies = state.copy(
        financialAccounts = state.financialAccounts + FinancialAccount("eval-india", "India bank", FinancialAccountType.BANK, openingBalanceMinor = 5_632_500, currencyCode = "INR"),
        transactions = listOf(
            tx("c1", 40.0, TransactionType.EXPENSE, "Food", DEFAULT_SAVINGS_ACCOUNT_ID, 12, 13, "Internet bill"),
            tx("c2", 15.0, TransactionType.EXPENSE, "Food", DEFAULT_SAVINGS_ACCOUNT_ID, 12, 13),
            tx("c3", 500.0, TransactionType.EXPENSE, "Food", "eval-india", 12, 15),
            tx("c4", 30.0, TransactionType.EXPENSE, "Transport", DEFAULT_BANK_ACCOUNT_ID, 12, 14, "Bus pass"),
            tx("c5", 45.0, TransactionType.EXPENSE, "Transport", DEFAULT_CASH_ACCOUNT_ID, 12, 11, "Taxi"),
            tx("c6", 1200.0, TransactionType.EXPENSE, "Transport", "eval-india", 12, 9, "Train")
        ),
        groups = listOf(FriendGroup("grp-trip", "Trip", listOf("Robin", "Alex"), expenses = listOf(SharedExpense("s1", "101", 4_000, "Alex", listOf("Robin", "Alex"), day(12, 15), category = "Food"))))
    )

    /**
     * The same ledger with 36 more accounts, 40 in all. The overview lists 30, so Wallet 27 to Wallet 36
     * are only in the tools. Wallet n holds n × 1000 + 7 euros, so each balance is easy to tell apart.
     */
    val large = state.copy(
        financialAccounts = state.financialAccounts + (1..36).map {
            FinancialAccount("eval-wallet-$it", "Wallet $it", FinancialAccountType.CASH, openingBalanceMinor = (it * 1000L + 7) * 100)
        }
    )
}
