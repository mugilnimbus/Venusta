package com.venusta.app.assistant

import com.venusta.app.data.AccountTransfer
import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.DEFAULT_SAVINGS_ACCOUNT_ID
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FriendGroup
import com.venusta.app.data.SharedExpense
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionType
import com.venusta.app.eval.EvalLedger
import com.venusta.app.ledger.PersonalBook
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class EntrySearchTest {
    @Test fun `a look-up counts personal and shared records on the same day`() {
        val date = LocalDate.of(2026, 8, 25)
        val state = FinanceState(
            ownerName = "You",
            transactions = listOf(Transaction("personal", 2_100, TransactionType.EXPENSE, "Other", "Bank", date.toEpochDay())),
            groups = listOf(
                FriendGroup(
                    id = "group", name = "Home", members = listOf("You", "Sam"),
                    expenses = listOf(SharedExpense("shared", "Groceries", 4_000, "Sam", listOf("You", "Sam"), date.toEpochDay()))
                )
            )
        )

        val spending = ledgerEntries(PersonalBook(state)).filter { it.date == date && it.spentMinor > 0 }
        assertEquals(setOf("transaction:personal", "group:group:shared"), spending.map { it.ref }.toSet())
        assertEquals(4_100, spending.sumOf { it.spentMinor })
    }

    @Test fun `the account of an entry is the one that moved, not one with a similar name`() {
        val day = LocalDate.of(2026, 12, 15).toEpochDay()
        val people = listOf("Robin", "Alex")
        val state = EvalLedger.twoCurrencies.copy(
            transfers = listOf(AccountTransfer("t", 1_000, DEFAULT_SAVINGS_ACCOUNT_ID, "eval-india", day, receivedMinor = 90_000)),
            groups = listOf(FriendGroup("g", "Trip", people, expenses = listOf(
                SharedExpense("own", "Hotel", 4_000, "Robin", people, day, account = "eval-india", accountAmountMinor = 360_000),
                SharedExpense("other", "Taxi", 2_000, "Alex", people, day, account = DEFAULT_BANK_ACCOUNT_ID)
            )))
        )
        val accounts = ledgerEntries(PersonalBook(state)).associate { it.ref to it.accountIds.toList() }
        assertEquals(listOf("eval-india"), accounts["transaction:c3"])
        assertEquals("India bank contains the name Bank", listOf("eval-india"), accounts["group:g:own"])
        assertEquals("Alex paid, so none of the user's accounts did", emptyList<String>(), accounts["group:g:other"])
        assertEquals("the paying account comes first", listOf(DEFAULT_SAVINGS_ACCOUNT_ID, "eval-india"), accounts["transfer:t"])
    }
}
