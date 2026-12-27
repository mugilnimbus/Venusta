package com.venusta.app

import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import com.venusta.app.assistant.FinanceAssistantInferenceLocation
import com.venusta.app.data.TransactionType
import com.venusta.app.data.accountName
import java.io.File
import java.time.LocalDate
import java.util.UUID
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/**
 * Talks to the real models: a signed-in dev server and Nimbus AI Dev on this phone. Runs only in Venusta Dev.
 * A place that is not set up is skipped. Answers are compared with the ledger, not with a fixed text.
 * It uses the screen the way a screen reader does, so animations and drawing run with their normal timing.
 */
class AssistantFullDeviceTest {
    @get:Rule val screen = ActivityScenarioRule(MainActivity::class.java)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private lateinit var model: FinanceViewModel
    private val chat get() = model.assistantState.value
    private val ledger get() = model.state.value
    private val phone = FinanceAssistantInferenceLocation.ON_DEVICE
    private val server = FinanceAssistantInferenceLocation.PRIVATE_SERVER

    @Before fun openAFreshChat() {
        assumeTrue("Runs only in Venusta Dev", context.packageName.endsWith(".dev"))
        screen.scenario.onActivity { model = ViewModelProvider(it)[FinanceViewModel::class.java] }
        tap("Ask, or add an entry…")
        instrumentation.runOnMainSync { model.clearAssistantConversation() }
        // A test that failed half way leaves its entry, and the app then warns about a duplicate.
        instrumentation.runOnMainSync {
            ledger.transactions.filter { it.category == "Eating out" && it.amountMinor in setOf(1_240L, 1_560L) }.forEach { model.edits.entries.deleteTransaction(it.id) }
        }
        waitFor(10, "an empty chat") { chat.messages.isEmpty() && chat.conversationId.isNotBlank() }
    }

    private fun waitFor(seconds: Int, what: String, ready: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + seconds * 1000L
        while (!ready()) {
            if (SystemClock.uptimeMillis() > end) {
                File(context.cacheDir, "failure.png").outputStream().use { instrumentation.uiAutomation.takeScreenshot()?.compress(android.graphics.Bitmap.CompressFormat.PNG, 90, it) }
                Log.i(TAG, "On screen: " + nodes().mapNotNull { (it.text ?: it.contentDescription)?.toString()?.take(40) })
                Log.i(TAG, "Undo of: " + chat.messages.filter { it.undo != null }.map { "${it.text.take(60)} undone=${it.undo?.undone}" })
            }
            if (SystemClock.uptimeMillis() > end) throw AssertionError("No $what after $seconds s. Error: ${chat.error}. Last: ${chat.messages.lastOrNull()?.text}")
            SystemClock.sleep(100)
        }
    }

    private fun nodes(): List<AccessibilityNodeInfo> {
        fun below(node: AccessibilityNodeInfo?): List<AccessibilityNodeInfo> =
            if (node == null) emptyList() else listOf(node) + (0 until node.childCount).flatMap { below(node.getChild(it)) }
        // Android keeps old button states for a moment, so each look reads the screen again.
        instrumentation.uiAutomation.clearCache()
        return below(instrumentation.uiAutomation.rootInActiveWindow)
    }

    /** Presses the last button with this name, as a person would after the newest message, and scrolls down to it if needed. */
    private fun tap(name: String) = waitFor(10, "button $name") {
        val shown = nodes()
        val named = shown.lastOrNull { it.text?.toString()?.trim() == name || it.contentDescription?.toString()?.trim() == name }
        val button = generateSequence(named) { it.parent }.firstOrNull { it.isClickable }?.takeIf { it.isEnabled }
        if (button == null) shown.lastOrNull { it.isScrollable }?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
        button?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
    }.also { SystemClock.sleep(300) }

    private fun write(text: String) = waitFor(10, "message box") {
        nodes().lastOrNull { it.isEditable }?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT,
            Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }) == true
    }

    private fun runOn(place: FinanceAssistantInferenceLocation) {
        assumeTrue("$place is not set up", if (place == phone) chat.runtimeInstalled else chat.remoteConfigured)
        instrumentation.runOnMainSync { model.switchAssistantLocation(place) }
        waitFor(20, "switch to $place") { !chat.busy && chat.settings.inferenceLocation == place }
    }

    private fun ask(text: String): String {
        val before = chat.messages.size
        val started = System.nanoTime()
        write(text)
        tap("Send")
        waitFor(150, "answer to: ${text.take(60)}") { !chat.busy && (chat.messages.size > before + 1 || chat.entryDrafts.isNotEmpty() || chat.error != null) }
        val answer = chat.messages.drop(before + 1).joinToString(" ") { it.text }
        Log.i(TAG, "${chat.settings.inferenceLocation} ${(System.nanoTime() - started) / 1_000_000_000}s Q ${text.take(70)} A ${answer.take(300)} cards=${chat.entryDrafts.size} error=${chat.error}")
        assertNull("error after: ${text.take(60)}", chat.error)
        return answer
    }

    private fun foodThisMonth(): Long = ledger.transactions
        .filter { it.type == TransactionType.EXPENSE && it.category == "Food" && it.epochDay >= LocalDate.now().withDayOfMonth(1).toEpochDay() && it.epochDay <= LocalDate.now().toEpochDay() }
        .sumOf { it.amountMinor }

    private fun askForTheFoodTotal() {
        val total = "%,d.%02d".format(foodThisMonth() / 100, foodThisMonth() % 100)
        val answer = ask("How much did I spend on food this month?")
        assertTrue("expected $total in: $answer", total in answer || total.removeSuffix(".00") in answer)
    }

    // ---------- moving a long chat ----------

    @Test fun aLongServerChatMovesToThisPhoneAndBack() {
        assumeTrue("Nimbus AI is not installed", chat.runtimeInstalled)
        runOn(server)
        sendLongNotes()
        Log.i(TAG, "chat characters ${chat.messages.sumOf { it.text.length }}")
        askForTheFoodTotal()
        runOn(phone); askForTheFoodTotal()
        runOn(server); askForTheFoodTotal()
        assertTrue("the chat is kept", chat.messages.size >= 20)
    }

    /** More text than the phone's model can hold at once. */
    @Test fun aChatLongerThanTheContextOnThisPhone() {
        runOn(phone)
        sendLongNotes()
        askForTheFoodTotal()
        ask("Hello again")
    }

    private fun sendLongNotes() = repeat(7) { round ->
        val shops = (1..38).joinToString(", ") { "shop $it was ${it * (round + 1) + 3}.${10 + it} EUR on ${it % 28 + 1} November" }
        ask("Do not add anything. Just remember note ${round + 1} and answer only OK: $shops")
    }

    // ---------- many messages on this phone ----------

    /** A person's mixed messages, one after the other: every one must be answered without an error. */
    @Test fun manyMessagesOnThisPhone() {
        runOn(phone)
        val before = ledger.transactions
        listOf(
            "Hello", "How much money do I have?", "How much did I spend this month?", "And on food?",
            "Which was my largest expense?", "Who owes me money?", "Thanks", "What bills are due soon?"
        ).forEach(::ask)
        ask("Spent 12.40 on lunch today from Savings"); assertEquals(1_240L, chat.entryDrafts.single().amountMinor); tap("Cancel")
        waitFor(10, "cancel") { chat.entryDrafts.isEmpty() }
        ask("Spent 8 on coffee and 23.50 on groceries from Savings"); assertEquals(setOf(800L, 2_350L), chat.entryDrafts.map { it.amountMinor }.toSet())
        instrumentation.runOnMainSync { model.clearAssistantConversation() }
        waitFor(10, "an empty chat") { chat.messages.isEmpty() && !chat.busy }
        ask("Wie viel habe ich diesen Monat für Essen ausgegeben?")
        ask("Explain in detail, with examples, ten ways to save money every month. Write at least 600 words.")
        ask("Which of those is the best for me?")
        askForTheFoodTotal()
        assertEquals("nothing is saved without Save", before, ledger.transactions)
    }

    /** The model can send several entries in one reply or one after the other; each must get its card every time. */
    @Test fun severalEntriesInOneMessageOnThisPhone() {
        runOn(phone)
        repeat(3) {
            listOf(
                "Spent 8 on coffee and 23.50 on groceries from Savings" to listOf(800L, 2_350L),
                "Spent 8 on coffee, 23.50 on groceries and 15 on a taxi, all from Savings" to listOf(800L, 1_500L, 2_350L)
            ).forEach { (message, amounts) ->
                ask(message)
                assertEquals(message, amounts, chat.entryDrafts.map { it.amountMinor }.sorted())
                instrumentation.runOnMainSync { model.clearAssistantConversation() }
                waitFor(10, "an empty chat") { chat.messages.isEmpty() && !chat.busy }
            }
        }
    }

    /** Clearing the chat and leaving the app in the middle of one must not break the next message. */
    @Test fun anInterruptedAnswerDoesNotBreakTheChat() {
        runOn(phone)
        ask("Hello")
        write("Explain in detail ten ways to save money every month."); tap("Send")
        waitFor(60, "some text") { chat.partial.isNotBlank() }
        instrumentation.runOnMainSync { model.clearAssistantConversation() }
        waitFor(10, "an empty chat") { !chat.busy && chat.messages.isEmpty() }
        askForTheFoodTotal()
        write("Explain in detail five ways to save money every month."); tap("Send")
        waitFor(60, "some text") { chat.partial.isNotBlank() }
        val messages = chat.messages.size
        instrumentation.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
        waitFor(150, "an answer while the app is hidden") { !chat.busy }
        Log.i(TAG, "hidden: messages ${chat.messages.size - messages} error=${chat.error}")
        assertNull(chat.error)
        assertTrue(chat.messages.size > messages)
    }

    // ---------- entries ----------

    private fun anEntryIsPreparedSavedAndUndone(place: FinanceAssistantInferenceLocation) {
        runOn(place)
        val before = ledger.transactions
        ask("Spent 12.40 on lunch today from Savings")
        val card = chat.entryDrafts.single()
        assertEquals(1_240L, card.amountMinor); assertEquals("Savings", card.accountName); assertEquals(LocalDate.now(), card.date)
        assertEquals("nothing is saved before Save", before, ledger.transactions)
        tap("Save")
        waitFor(10, "saved entry") { ledger.transactions.size == before.size + 1 }
        tap("Undo")
        waitFor(10, "undo") { ledger.transactions.size == before.size }
    }

    @Test fun anEntryOnTheServer() = anEntryIsPreparedSavedAndUndone(server)
    @Test fun anEntryOnThisPhone() = anEntryIsPreparedSavedAndUndone(phone)

    @Test fun theServerEditsAndDeletesAnEntry() {
        runOn(server)
        ask("Spent 12.40 on lunch today from Savings"); tap("Save")
        val id = { ledger.transactions.lastOrNull { it.amountMinor in setOf(1_240L, 1_560L) }?.id }
        waitFor(10, "saved entry") { id() != null }
        ask("Change that lunch to 15.60"); assertEquals(1_240L, ledger.transactions.single { it.id == id() }.amountMinor)
        tap("Save change"); waitFor(10, "edit") { ledger.transactions.any { it.amountMinor == 1_560L } }
        ask("Delete that lunch entry"); tap("Delete")
        waitFor(10, "delete") { id() == null }
        // Entry, edit and delete each have their own Undo; the last one belongs to the delete.
        waitFor(10, "Undo of the delete") { chat.messages.count { it.undo != null } == 3 }; SystemClock.sleep(500)
        tap("Undo"); waitFor(10, "undo of the delete") { id() != null }
        ask("Delete the 15.60 lunch entry"); tap("Delete"); waitFor(10, "second delete") { id() == null }
    }

    // ---------- invoices ----------

    private fun anInvoiceBecomesACard(place: FinanceAssistantInferenceLocation, file: String) {
        runOn(place)
        val before = ledger.transactions
        val copy = File(context.cacheDir, "invoice_ai/${UUID.randomUUID()}-$file").apply { parentFile!!.mkdirs() }
        instrumentation.context.assets.open("invoices/$file").use { input -> copy.outputStream().use(input::copyTo) }
        val started = System.nanoTime()
        instrumentation.runOnMainSync { model.scanAssistantPhoto(Uri.fromFile(copy)) }
        waitFor(120, "invoice card") { !chat.busy && (chat.entryDrafts.isNotEmpty() || chat.error != null) }
        copy.delete()
        assertNull(chat.error)
        val card = chat.entryDrafts.single()
        Log.i(TAG, "$place $file ${(System.nanoTime() - started) / 1_000_000_000}s total=${card.amountMinor} lines=${card.lines.map { it.description to it.amountMinor }} checked=${card.totalCrossChecked} warnings=${card.warnings}")
        assertEquals("the total printed on the receipt", 1_760L, card.amountMinor)
        assertEquals("lines add up to the total", card.amountMinor, card.lines.sumOf { it.amountMinor })
        assertEquals(before, ledger.transactions)
        tap("Cancel")
        waitFor(10, "cancel") { chat.entryDrafts.isEmpty() }
        assertEquals(before, ledger.transactions)
    }

    @Test fun anInvoicePhotoOnTheServer() = anInvoiceBecomesACard(server, "venusta-test-market-receipt.png")
    @Test fun anInvoicePdfOnTheServer() = anInvoiceBecomesACard(server, "venusta-test-market-receipt.pdf")
    @Test fun anInvoicePhotoOnThisPhone() = anInvoiceBecomesACard(phone, "venusta-test-market-receipt.png")
    @Test fun anInvoicePdfOnThisPhone() = anInvoiceBecomesACard(phone, "venusta-test-market-receipt.pdf")

    private companion object { const val TAG = "VenustaTest" }
}
