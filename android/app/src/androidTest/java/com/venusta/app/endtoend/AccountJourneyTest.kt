package com.venusta.app.endtoend

import com.venusta.app.FinanceViewModel
import com.venusta.app.MainActivity
import android.view.WindowManager
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import com.venusta.app.data.AccountDeletionResponse
import com.venusta.app.data.ScannedPhoto
import com.venusta.app.data.SyncPhase
import com.venusta.app.data.TransactionType
import com.venusta.app.data.decryptBackup
import com.venusta.app.data.encryptBackup
import com.venusta.app.ledger.GroupBook
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * The life of an account and its data: sign in and out, erase, backup and restore, a group with a second person, and
 * permanent deletion. Uses the real app and a dev server, never a live one. Two people take turns on the same phone.
 *
 * Arguments: `invite` is a dev server invite code for two new accounts; `username` and `password` sign in the usual test account at the end.
 */
class AccountJourneyTest {
    @get:Rule val screen = ActivityScenarioRule(MainActivity::class.java)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val arguments = InstrumentationRegistry.getArguments()
    private val invite = arguments.getString("invite").orEmpty()
    private lateinit var model: FinanceViewModel
    private val ledger get() = model.state.value
    private val mark = (System.currentTimeMillis() % 1_000_000).toString()
    private val password = UUID.randomUUID().toString()
    private val today = LocalDate.now()

    @Before fun onlyInTheDevApp() {
        assumeTrue("Runs only in Venusta Dev", instrumentation.targetContext.packageName.endsWith(".dev"))
        assumeTrue("Needs a dev server invite", invite.isNotBlank())
        screen.scenario.onActivity { model = ViewModelProvider(it)[FinanceViewModel::class.java] }
        erase()
    }

    @After fun signInTheUsualAccount() {
        val username = arguments.getString("username") ?: return
        if (!::model.isInitialized) return
        erase()
        wait<Unit>("usual sign-in") { model.login(DEV_SERVER, username, arguments.getString("password").orEmpty(), it) }.getOrThrow()
    }

    private fun main(action: () -> Unit) = instrumentation.runOnMainSync(action)

    private fun <T> wait(what: String, start: ((Result<T>) -> Unit) -> Unit): Result<T> {
        val done = CountDownLatch(1); var result: Result<T>? = null
        main { start { result = it; done.countDown() } }
        assertTrue("No answer: $what", done.await(30, TimeUnit.SECONDS))
        return result!!
    }

    private fun until(what: String, ready: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!ready()) { assertTrue("Did not happen: $what", System.currentTimeMillis() < end); Thread.sleep(50) }
    }

    private fun erase() {
        main { model.reset() }
        until("signed out") { model.syncState.value.phase == SyncPhase.SIGNED_OUT }
        assertTrue(ledger.transactions.isEmpty() && ledger.groups.isEmpty())
    }

    private fun signUp(username: String, name: String) =
        wait<Unit>("sign-up") { model.register(DEV_SERVER, invite, username, name, password, it) }.getOrThrow()
    private fun signIn(username: String) = wait<Unit>("sign-in") { model.login(DEV_SERVER, username, password, it) }
    private fun sync() = wait<Unit>("sync") { model.syncNow(it) }.getOrThrow()
    private fun spend(cents: Long) = main {
        model.edits.entries.saveTransaction(amountMinor = cents, type = TransactionType.EXPENSE, category = "Food", account = ledger.financialAccounts.first().id,
            date = today, note = "Test $cents")
    }
    private fun amounts() = ledger.transactions.map { it.amountMinor }.sorted()

    @Test fun entriesReturnAfterSignOutEraseAndRestore() {
        val ada = "ada$mark"
        signUp(ada, "Ada")
        spend(1_111); spend(2_222); sync()
        main { model.logout() }
        until("signed out") { model.syncState.value.phase == SyncPhase.SIGNED_OUT }
        assertEquals("Signing out keeps the entries on the phone", listOf(1_111L, 2_222L), amounts())
        assertTrue("A wrong password is refused", wait<Unit>("wrong password") { model.login(DEV_SERVER, ada, "wrong-$password", it) }.isFailure)
        signIn(ada).getOrThrow()
        assertEquals("Signing in again makes no copies", listOf(1_111L, 2_222L), amounts())

        val backup = encryptBackup(model.exportJson(), password)
        assertFalse("The backup is unreadable without the password", backup.contains("Test 1111"))
        assertTrue(runCatching { decryptBackup(backup, "wrong-$password") }.isFailure)
        spend(3_333); sync()
        main { model.importJson(decryptBackup(backup, password)).getOrThrow() }
        assertEquals("The backup brings back exactly its own entries", listOf(1_111L, 2_222L), amounts())
        assertTrue(model.importJson("{\"schemaVersion\":99}").isFailure)
        assertEquals("A damaged backup changes nothing", listOf(1_111L, 2_222L), amounts())

        sync()
        android.util.Log.i("VenustaTest", "after restore and sync: ${amounts()}")
        erase()
        signIn(ada).getOrThrow()
        android.util.Log.i("VenustaTest", "after erase and sign-in: ${amounts()}")
        assertTrue("Erasing the phone keeps the server's copy: ${amounts()}", amounts().containsAll(listOf(1_111L, 2_222L)))
        wait<AccountDeletionResponse>("deletion") { model.deleteCloudAccount(ada, password, true, it) }.getOrThrow()
        assertTrue(ledger.transactions.isEmpty())
        assertTrue("A deleted account cannot sign in", signIn(ada).isFailure)
    }

    @Test fun erasingDuringASyncStaysErased() {
        val eve = "evee$mark"
        signUp(eve, "Eve")
        spend(5_555); sync()
        // The erase meets the sync at a different moment each time.
        for (delayMillis in listOf(0L, 20L, 60L)) {
            runBlocking { model.photos.add(ScannedPhoto("photo", 1), byteArrayOf(1)) }
            main { model.syncNow {} }
            Thread.sleep(delayMillis)
            erase()
            Thread.sleep(1_500)
            assertEquals("The running sync signed the app in again", SyncPhase.SIGNED_OUT, model.syncState.value.phase)
            assertTrue("The running sync brought entries back: ${amounts()}", ledger.transactions.isEmpty())
            assertNull("The scanned photo is still there", runBlocking { model.photos.jpeg("photo") })
            signIn(eve).getOrThrow()
            assertEquals(listOf(5_555L), amounts())
        }
        wait<AccountDeletionResponse>("deletion") { model.deleteCloudAccount(eve, password, true, it) }.getOrThrow()
    }

    @Test fun twoPeopleShareAGroupAndOneLeavesForGood() {
        val cara = "cara$mark"; val dev = "deva$mark"
        signUp(cara, "Cara")
        spend(4_444)
        main { model.edits.groups.createGroup("Trip$mark", listOf("Cara")) }
        val group = ledger.groups.single().id
        sync()
        main { model.edits.groups.addSharedExpense(group, "Hotel", 10_000, "Cara", listOf("Cara"), today, "") }
        val code = wait<String>("group invite") { model.createGroupInvite(group, it) }.getOrThrow()

        erase(); signUp(dev, "Deva")
        wait<String>("join") { model.joinGroup(code, it) }.getOrThrow()
        assertTrue("The second person sees only the group", ledger.transactions.isEmpty())
        assertEquals("Hotel", ledger.groups.single().expenses.single().title)
        assertTrue(ledger.groups.single().members.containsAll(listOf("Cara", "Deva")))
        main { model.edits.groups.addSharedExpense(group, "Dinner", 3_000, "Deva", listOf("Cara", "Deva"), today, "") }
        sync()

        erase(); signIn(cara).getOrThrow()
        ledger.groups.single().let { shared ->
            assertEquals(setOf("Hotel", "Dinner"), shared.expenses.map { it.title }.toSet())
            assertEquals(mapOf("Cara" to -1_500L, "Deva" to 1_500L), GroupBook(shared, "EUR").balances(LocalDate.MAX).filterValues { it != 0L })
        }
        assertEquals(listOf(4_444L), amounts())

        erase(); signIn(dev).getOrThrow()
        wait<AccountDeletionResponse>("deletion") { model.deleteCloudAccount(dev, password, true, it) }.getOrThrow()
        signIn(cara).getOrThrow()
        ledger.groups.single().let { shared ->
            assertEquals("The group keeps its history", setOf("Hotel", "Dinner"), shared.expenses.map { it.title }.toSet())
            assertFalse("The name of the deleted person is gone: ${shared.members}", shared.toString().contains("Deva"))
            assertEquals("The amounts owed stay", -1_500L, GroupBook(shared, "EUR").balances(LocalDate.MAX)["Cara"])
        }
        wait<AccountDeletionResponse>("deletion") { model.deleteCloudAccount(cara, password, true, it) }.getOrThrow()
    }

    @Test fun privacySettingsReachTheWindow() {
        fun secured(): Boolean { var on = false; screen.scenario.onActivity { on = it.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0 }; return on }
        val before = ledger.privacy
        main { model.edits.preferences.updatePrivacyPreferences(before.copy(blockScreenshots = true)) }
        until("screenshots blocked") { secured() }
        main { model.edits.preferences.updatePrivacyPreferences(before.copy(blockScreenshots = false)) }
        until("screenshots allowed") { !secured() }
    }

    private companion object { const val DEV_SERVER = "http://127.0.0.1:18080" }
}
