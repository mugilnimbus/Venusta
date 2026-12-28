package com.venusta.app.ledger

import androidx.compose.material.icons.filled.Category
import com.venusta.app.data.AccountTransfer
import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.DEFAULT_CASH_ACCOUNT_ID
import com.venusta.app.data.DEFAULT_CREDIT_CARD_ACCOUNT_ID
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.FriendGroup
import com.venusta.app.data.GroupMemberAccount
import com.venusta.app.data.Loan
import com.venusta.app.data.LoanDirection
import com.venusta.app.data.LoanFee
import com.venusta.app.data.Settlement
import com.venusta.app.data.SharedExpense
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionLineItem
import com.venusta.app.data.TransactionType
import java.math.BigDecimal
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class PersonalBookTest {
    private val bank = DEFAULT_BANK_ACCOUNT_ID
    private val card = DEFAULT_CREDIT_CARD_ACCOUNT_ID
    private fun day(month: Int, day: Int) = LocalDate.of(2026, month, day).toEpochDay()
    /** Every change to an own account, with money arriving as a positive amount. */
    private fun changes(state: FinanceState) = PersonalBook(state).journal.entries.flatMap { it.postings }
        .mapNotNull { posting -> (posting.account.key as? AccountKey.Own)?.let { it.accountId to posting.amountMinor } }
    private val sentOn = LocalDate.of(2026, 3, 10)
    private val eurBank = FinancialAccount("acc-ie", "Irish bank", FinancialAccountType.BANK, openingBalanceMinor = 200_000, openingEpochDay = day(1, 1))
    private val inrBank = FinancialAccount("acc-in", "Indian bank", FinancialAccountType.BANK, currencyCode = "INR", openingEpochDay = day(1, 1))
    private val transfer = AccountTransfer("tr-fx", 100_000, "acc-ie", "acc-in", sentOn.toEpochDay(), receivedMinor = 9_025_000)
    private fun twoCountries(vararg transfers: AccountTransfer) = FinanceState(currencyCode = "EUR", financialAccounts = listOf(eurBank, inrBank), transfers = transfers.toList())

    @Test fun `every kind of record becomes one entry`() {
        val state = mixedLedgerState()
        val entries = PersonalBook(state).journal.entries.groupBy { it.record.kind }.mapValues { it.value.size }
        assertEquals(state.transactions.size, entries[RecordKind.TRANSACTION])
        assertEquals(state.transfers.size, entries[RecordKind.TRANSFER])
        assertEquals("one entry is between two other members", 3, entries[RecordKind.GROUP_ENTRY])
        assertEquals("one settlement is between two other members", 2, entries[RecordKind.SETTLEMENT])
        assertEquals(state.loans.size, entries[RecordKind.LOAN])
        assertEquals(1, entries[RecordKind.LOAN_RECONCILIATION])
        assertEquals("one payment has no loan any more", 5, entries[RecordKind.LOAN_PAYMENT])
        assertEquals("rent of the cafe is not the user's money", 7, entries[RecordKind.INVESTMENT_ENTRY])
        assertEquals(2, entries[RecordKind.OPENING])
    }

    @Test fun `a split receipt takes the total once and fills every category`() {
        val split = Transaction("t", 900, TransactionType.EXPENSE, "Mixed", bank, day(1, 1), lineItems = listOf(TransactionLineItem("a", "Milk", 400, "Food"), TransactionLineItem("b", "Bus", 500, "Transport")))
        val postings = PersonalBook(FinanceState(transactions = listOf(split))).journal.entries.single().postings
        assertEquals(listOf(AccountKey.Own(bank) to -900L, AccountKey.Category("Food") to 400L, AccountKey.Category("Transport") to 500L), postings.map { it.account.key to it.amountMinor })
    }

    @Test fun `a card owes more after a purchase and less after it is paid`() {
        val state = FinanceState(
            transactions = listOf(Transaction("t", 4_000, TransactionType.EXPENSE, "Food", card, day(3, 1))),
            transfers = listOf(AccountTransfer("tr", 3_000, bank, card, day(3, 5)))
        )
        assertEquals(4_000L, PersonalBook(state).balance(card, LocalDate.of(2026, 3, 4)))
        assertEquals(1_000L, PersonalBook(state).balance(card, LocalDate.of(2026, 3, 5)))
        assertEquals(-3_000L, PersonalBook(state).balance(bank, LocalDate.of(2026, 3, 5)))
    }

    @Test fun `only the owners part of a group moves their accounts`() {
        val group = FriendGroup("g", "Trip", listOf("You", "Ana", "Ben"),
            expenses = listOf(
                SharedExpense("mine", "Dinner", 1_000, "You", listOf("You", "Ana"), day(4, 1), account = bank),
                SharedExpense("hers", "Taxi", 900, "Ana", listOf("You", "Ana"), day(4, 2), account = bank)
            ),
            settlements = listOf(
                Settlement("others", "Ana", "Ben", 100, day(4, 5)), Settlement("in", "Ana", "You", 200, day(4, 4)), Settlement("out", "You", "Ana", 500, day(4, 3))
            ))
        assertEquals(listOf(bank to -1_000L, bank to -500L, bank to 200L), changes(FinanceState(groups = listOf(group))))
    }

    @Test fun `the owner is known by user id when an entry still has an old name`() {
        val group = FriendGroup("g", "Trip", listOf("You", "Ana"), memberAccounts = listOf(GroupMemberAccount("u1", "you", "You"), GroupMemberAccount("u2", "ana", "Ana")),
            expenses = listOf(SharedExpense("e", "Dinner", 1_000, "Old name", listOf("You", "Ana"), day(4, 1), account = bank, paidByUserId = "u1")))
        assertEquals(listOf(bank to -1_000L), changes(FinanceState(groups = listOf(group))))
    }

    @Test fun `records before the tracking start do not change the balance`() {
        val state = FinanceState().let { base -> base.copy(
            financialAccounts = base.financialAccounts.map { if (it.id == bank) it.copy(openingBalanceMinor = 50_000, openingEpochDay = day(2, 1)) else it },
            transactions = listOf(Transaction("old", 700, TransactionType.EXPENSE, "Food", "bank", day(1, 15)), Transaction("new", 300, TransactionType.EXPENSE, "Food", "bank", day(2, 15)))
        ) }
        assertEquals(49_700L, PersonalBook(state).balance(bank, LocalDate.of(2026, 2, 28)))
    }

    @Test fun `sending 1000 eur and receiving 90250 inr keeps both balances exact`() {
        val book = PersonalBook(twoCountries(transfer))
        assertEquals(100_000L, book.balance("acc-ie", sentOn))
        assertEquals(9_025_000L, book.balance("acc-in", sentOn))
        assertEquals(BigDecimal("90.25"), exchangeRate(transfer.amountMinor, transfer.receivedMinor!!))
    }

    @Test fun `a transfer between currencies without the amount received moves nothing`() {
        val book = PersonalBook(twoCountries(transfer.copy(receivedMinor = null)))
        assertEquals(200_000L, book.balance("acc-ie", sentOn))
        assertEquals(0L, book.balance("acc-in", sentOn))
        assertEquals(listOf("Transfer"), book.incomplete)
    }

    /** A settlement posts to the account the owner chose. */
    @Test fun `settlement posts to the chosen owned account`() {
        val day = LocalDate.of(2026, 1, 1).toEpochDay()
        fun state(account: String?) = FinanceState(groups = listOf(FriendGroup(
            id = "g", name = "Trip", members = listOf("You", "Asha"),
            settlements = listOf(Settlement("s", "Asha", "You", 10_000, day, account = account))
        )))
        val toCash = PersonalBook(state(DEFAULT_CASH_ACCOUNT_ID))
        assertEquals(10_000L, toCash.balance(DEFAULT_CASH_ACCOUNT_ID, LocalDate.MAX))
        assertEquals(0L, toCash.balance(DEFAULT_BANK_ACCOUNT_ID, LocalDate.MAX))
        // Old records and accounts that belong to another member fall back to Bank.
        assertEquals(10_000L, PersonalBook(state(null)).balance(DEFAULT_BANK_ACCOUNT_ID, LocalDate.ofEpochDay(day)))
        assertEquals(10_000L, PersonalBook(state("someone-elses-account")).balance(DEFAULT_BANK_ACCOUNT_ID, LocalDate.ofEpochDay(day)))
    }

    private fun dinner(paidFrom: String, realAmount: Long?) = FriendGroup("g", "Trip", listOf("You", "Ana"),
        expenses = listOf(SharedExpense("e", "Dinner", 1_000, "You", listOf("You", "Ana"), sentOn.toEpochDay(), account = paidFrom, accountAmountMinor = realAmount)))

    @Test fun `a euro expense paid from a rupee account takes the rupees that really left it`() {
        val book = PersonalBook(twoCountries().copy(groups = listOf(dinner("acc-in", 91_300))))
        assertEquals(-91_300L, book.balance("acc-in", sentOn))
        assertEquals("Ana owes her share in euro", 500L, Figures(book, sentOn).groupsOweUser)
        assertEquals(emptyList<String>(), book.incomplete)
    }

    @Test fun `a fee is spent once, and the loan or the account pays it`() {
        val loan = Loan("l", "Bank", LoanDirection.BORROWED, 100_000, bank, day(1, 1), initialAccountChangeMinor = 100_000)
        fun spentOwedAndBank(fee: LoanFee): Triple<Long, Long, Long> {
            val item = loan.copy(fees = listOf(fee))
            val book = PersonalBook(FinanceState(loans = listOf(item)))
            val spent = book.journal.entries.flatMap { it.postings }.filter { it.account.key == AccountKey.LoanFees("l") }.sumOf { it.amountMinor }
            return Triple(spent, loanOutstandingPrincipal(item, book.state), book.balance(bank, LocalDate.of(2026, 2, 1)))
        }
        assertEquals(Triple(5_000L, 105_000L, 100_000L), spentOwedAndBank(LoanFee("f", day(1, 2), 5_000)))
        assertEquals(Triple(5_000L, 100_000L, 95_000L), spentOwedAndBank(LoanFee("f", day(1, 2), 5_000, bank)))
    }

    @Test fun `card debt that becomes a loan is never counted twice`() {
        val spent = listOf(Transaction("t", 250_000, TransactionType.EXPENSE, "Shopping", card, day(1, 1)))
        val loan = Loan("l", "Bank", LoanDirection.BORROWED, 200_000, card, day(2, 1), initialAccountChangeMinor = 200_000)
        val end = LocalDate.of(2026, 2, 1)
        val before = PersonalBook(FinanceState(transactions = spent))
        val after = PersonalBook(FinanceState(transactions = spent, loans = listOf(loan)))
        assertEquals(50_000L, after.balance(card, end))
        assertEquals(200_000L, loanOutstandingPrincipal(loan, after.state))
        assertEquals(Figures(before, end, "EUR").netWorth, Figures(after, end, "EUR").netWorth)
        fun expenses(book: PersonalBook) = book.journal.entries.flatMap { it.postings }.filter { it.account.kind == AccountKind.EXPENSE }.sumOf { it.amountMinor }
        assertEquals(expenses(before), expenses(after))
    }
}
