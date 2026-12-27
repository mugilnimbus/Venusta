package com.venusta.app.edits

import com.venusta.app.data.AppColorTheme
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FriendGroup
import com.venusta.app.data.Settlement
import com.venusta.app.data.SharedExpense
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreferenceEditsTest {
    private val ledger = MemoryLedger(FinanceState(groups = listOf(FriendGroup(
        "g", "Trip", listOf("You", "Asha"),
        expenses = listOf(SharedExpense("e", "Taxi", 2_000, "You", listOf("You", "Asha"), 1)), settlements = listOf(Settlement("s", "Asha", "You", 1_000, 2))
    ))))
    private val preferences = PreferenceEdits(ledger)

    @Test fun `a new name is used in every group entry`() {
        preferences.updateOwnerName(" Mira ")
        val group = ledger.state.groups.single()
        assertEquals(listOf("Mira", "Asha"), group.members)
        assertEquals("Mira" to listOf("Mira", "Asha"), group.expenses.single().let { it.paidBy to it.participants })
        assertEquals("Mira", group.settlements.single().to)
        assertEquals(listOf("UPSERT PROFILE"), ledger.synced)
    }

    @Test fun `only a real currency code is accepted`() {
        assertFalse(preferences.updateCurrency("EURO"))
        assertTrue(preferences.updateCurrency("inr"))
        assertEquals("INR", ledger.state.currencyCode)
    }

    @Test fun `the month starts on a day of the month`() {
        preferences.updateMonthStartDay(32)
        assertEquals(1, ledger.state.monthStartDay)
        preferences.updateMonthStartDay(25)
        assertEquals(25, ledger.state.monthStartDay)
    }

    @Test fun `the look of the app stays on this phone`() {
        preferences.updateColorTheme(AppColorTheme.OCEAN)
        assertEquals(AppColorTheme.OCEAN, ledger.state.colorTheme)
        assertTrue(ledger.operations.isEmpty())
    }
}
