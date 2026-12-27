package com.venusta.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.venusta.app.assistant.ledgerEntries
import com.venusta.app.data.FinanceRepository
import com.venusta.app.ledger.financeActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EntrySearchDeviceTest {
    @Test
    fun aPopulatedDayUsesTheCompleteActivityProjectionFromRestoredData() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val state = FinanceRepository.get(context).state.value
        val activityByDay = financeActivity(state).groupBy { it.epochDay }
        assumeTrue("Restore a backup with Activity entries before this device test", activityByDay.isNotEmpty())
        val (epochDay, activity) = activityByDay.maxBy { it.value.size }
        val found = ledgerEntries(state).filter { it.date.toEpochDay() == epochDay }.map { it.ref }.distinct()

        assertTrue(activity.isNotEmpty())
        assertEquals(activity.size, found.size)
    }
}
