package com.venusta.app.edits

import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.FriendGroup
import com.venusta.app.data.GroupMemberAccount
import com.venusta.app.data.SharedExpense
import com.venusta.app.data.TransactionType
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupEditsTest {
    private val day = LocalDate.of(2026, 4, 2)
    private val trip = FriendGroup("g", "Trip", listOf("You", "Asha", "Ben"), memberAccounts = listOf(GroupMemberAccount("u-asha", "asha", "Asha")))
    private val ledger = MemoryLedger(FinanceState(groups = listOf(trip)))
    private val groups = GroupEdits(ledger)
    private val group get() = ledger.state.groups.single()

    private fun saveDinner(id: String? = "d", amount: Long = 9_000) =
        groups.saveSharedEntry("g", id, "Dinner", amount, TransactionType.EXPENSE, "Eating out", DEFAULT_BANK_ACCOUNT_ID, "Asha", listOf("You", "Asha", "Asha"), day, "")

    @Test fun `the user is a member of every group they create`() {
        groups.createGroup("Flat", listOf("Ben", " Ben ", ""))
        assertEquals(listOf("You", "Ben"), ledger.state.groups.last().members)
    }

    @Test fun `a shared entry names who paid by account and each person once`() {
        saveDinner()
        val entry = group.expenses.single()
        assertEquals(listOf("You", "Asha"), entry.participants)
        assertEquals("u-asha", entry.paidByUserId)
        assertEquals("GROUP g", ledger.operations.single().let { "${it.scopeType} ${it.scopeId}" })
    }

    @Test fun `saving a shared entry again replaces it, and deleting removes it`() {
        saveDinner(); saveDinner(amount = 8_000)
        assertEquals(listOf(8_000L), group.expenses.map { it.amountMinor })
        groups.deleteSharedEntry("g", "d")
        assertTrue(group.expenses.isEmpty())
        assertEquals("DELETE GROUP_EXPENSE", ledger.synced.last())
    }

    @Test fun `only a settlement of the user touches their account`() {
        groups.saveSettlement("g", "mine", "You", "Asha", 1_000, day, DEFAULT_BANK_ACCOUNT_ID)
        groups.saveSettlement("g", "theirs", "Ben", "Asha", 1_000, day, DEFAULT_BANK_ACCOUNT_ID)
        val accounts = group.settlements.associate { it.id to it.account }
        assertEquals(DEFAULT_BANK_ACCOUNT_ID, accounts["mine"])
        assertNull(accounts["theirs"])
    }

    @Test fun `nobody settles with themselves`() {
        groups.saveSettlement("g", null, "You", "You", 1_000, day)
        assertTrue(ledger.operations.isEmpty())
    }

    private fun openIndianAccount() {
        ledger.state = ledger.state.copy(financialAccounts = ledger.state.financialAccounts + FinancialAccount("inr", "Indian bank", FinancialAccountType.BANK, currencyCode = "INR"))
    }

    @Test fun `what the user pays from an account in another currency needs the amount that left it`() {
        openIndianAccount()
        fun pay(real: Long?) = groups.saveSharedEntry("g", "e", "Taxi", 1_000, TransactionType.EXPENSE, "Travel", "inr", "You", listOf("You", "Asha"), day, "", accountAmountMinor = real)
        fun settle(real: Long?) = groups.saveSettlement("g", "s", "You", "Asha", 1_000, day, "inr", accountAmountMinor = real)
        pay(null); settle(null)
        assertTrue(ledger.operations.isEmpty())
        pay(90_250); settle(90_100)
        assertEquals(90_250L to 90_100L, group.expenses.single().accountAmountMinor to group.settlements.single().accountAmountMinor)
    }

    @Test fun `an edit keeps the amount that another member entered for their own account`() {
        val theirs = SharedExpense("e", "Hotel", 8_000, "Asha", listOf("You", "Asha"), day.toEpochDay(), account = "ashas-account", accountAmountMinor = 700_000)
        ledger.state = ledger.state.copy(groups = listOf(trip.copy(expenses = listOf(theirs))))
        groups.saveSharedEntry("g", "e", "Hotel Goa", 8_000, TransactionType.EXPENSE, "Travel", "ashas-account", "Asha", listOf("You", "Asha"), day, "")
        assertEquals("Hotel Goa" to 700_000L, group.expenses.single().let { it.title to it.accountAmountMinor })
    }
}
