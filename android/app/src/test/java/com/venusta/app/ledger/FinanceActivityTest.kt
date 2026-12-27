package com.venusta.app.ledger

import com.venusta.app.data.AccountTransfer
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.FriendGroup
import com.venusta.app.data.Settlement
import com.venusta.app.data.SharedExpense
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionType
import org.junit.Assert.assertEquals
import org.junit.Test

class FinanceActivityTest {

    @Test fun `unified activity includes personal and shared entries`() {
        val state = FinanceState(
            ownerName = "You",
            transactions = listOf(Transaction("meal", 1_000, TransactionType.EXPENSE, "Food", "Cash", 1)),
            groups = listOf(
                FriendGroup(
                    id = "group",
                    name = "Trip",
                    members = listOf("You", "Maya"),
                    expenses = listOf(SharedExpense("hotel", "Hotel", 6_000, "Maya", listOf("You", "Maya"), 2)),
                    settlements = listOf(Settlement("paid", "You", "Maya", 2_000, 3))
                )
            )
        )

        val activity = financeActivity(PersonalBook(state))
        assertEquals(3, activity.size)
        assertEquals(
            setOf(FinanceActivityKind.PERSONAL_EXPENSE, FinanceActivityKind.GROUP_EXPENSE, FinanceActivityKind.GROUP_SETTLEMENT),
            activity.map { it.kind }.toSet()
        )
        assertEquals(-3_000L, activity.single { it.kind == FinanceActivityKind.GROUP_EXPENSE }.signedAmountMinor)
    }

    @Test fun `a transfer shows the moved amount but adds nothing`() {
        val state = FinanceState(transfers = listOf(AccountTransfer("t1", 5_000, "bank", "cash", 20_000)))
        val row = financeActivity(PersonalBook(state)).single { it.transferId == "t1" }
        assertEquals(0L, row.signedAmountMinor)
        assertEquals(5_000L, row.movedAmountMinor)
    }

    @Test fun `each line is in the currency of its account`() {
        val state = FinanceState(currencyCode = "EUR", financialAccounts = listOf(FinancialAccount("india", "Indian bank", FinancialAccountType.BANK, currencyCode = "INR")),
            transactions = listOf(Transaction("t", 50_000, TransactionType.EXPENSE, "Food", "india", 1)))
        val line = financeActivity(PersonalBook(state)).single()
        assertEquals(-50_000L to "INR", line.signedAmountMinor to line.currencyCode)
    }
}
