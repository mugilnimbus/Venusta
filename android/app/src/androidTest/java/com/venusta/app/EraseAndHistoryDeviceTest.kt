package com.venusta.app

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import com.venusta.app.data.FinanceDatabase
import com.venusta.app.data.FinanceRepository
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionType
import java.io.File
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** The phone's database refuses work on the screen's thread, so only a phone test shows that. Uses its own empty ledger. */
class EraseAndHistoryDeviceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.applicationContext
    private val separate = object : ContextWrapper(app) {
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String, mode: Int) = app.getSharedPreferences("erase-test-$name", mode)
        override fun getFilesDir() = File(app.cacheDir, "erase-test").apply { mkdirs() }
    }
    private val database = FinanceDatabase.open(app, "erase-test.db")
    private val repository = FinanceRepository(separate, database)

    @After fun removeTestLedger() {
        database.close()
        app.deleteDatabase("erase-test.db")
        app.deleteSharedPreferences("erase-test-venusta")
        app.deleteSharedPreferences("erase-test-venusta_ledger_key")
        separate.filesDir.deleteRecursively()
    }

    private fun saveAndEdit() = instrumentation.runOnMainSync {
        val first = Transaction(id = "t1", amountMinor = 1200, type = TransactionType.EXPENSE, category = "Eating out", account = "Bank", epochDay = 20_000L, note = "Lunch")
        repository.update { it.copy(transactions = listOf(first)) }
        repository.update { it.copy(transactions = listOf(first.copy(amountMinor = 1500))) }
    }

    @Test fun anEditedEntryKeepsItsEarlierVersion() {
        saveAndEdit()
        assertFalse(repository.recordHistory("TRANSACTION", "SELF", "t1").isEmpty())
    }

    @Test fun erasingFromTheScreenRemovesEntriesAndEarlierVersions() {
        saveAndEdit()
        instrumentation.runOnMainSync { repository.reset() }
        assertTrue(repository.state.value.transactions.isEmpty())
        assertTrue(repository.recordHistory("TRANSACTION", "SELF", "t1").isEmpty())
    }
}
