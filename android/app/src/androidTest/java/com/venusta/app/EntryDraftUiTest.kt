package com.venusta.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.test.espresso.Espresso
import com.venusta.app.data.FriendGroup
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionType
import com.venusta.app.ui.LocalEntryDraftStore
import com.venusta.app.ui.entry.EntryDraftStore
import com.venusta.app.ui.entry.LoanEditorSheet
import com.venusta.app.ui.entry.ScheduledPaymentEditorSheet
import com.venusta.app.ui.entry.SharedEntryEditorSheet
import com.venusta.app.ui.entry.TransactionDraft
import com.venusta.app.ui.entry.TransactionEditorSheet
import com.venusta.app.ui.entry.TransferDialog
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Made-up forms only: nothing is saved to the ledger of the installed app. */
class EntryDraftUiTest {
    @get:Rule val compose = createComposeRule()
    private val store = EntryDraftStore()
    private var visible by mutableStateOf(true)

    private fun form(content: @Composable (close: () -> Unit) -> Unit) = compose.setContent {
        CompositionLocalProvider(LocalEntryDraftStore provides store) { MaterialTheme { if (visible) content { visible = false } } }
    }

    private fun transaction(existing: Transaction? = null, onSave: (TransactionDraft) -> Unit = {}) {
        form { close ->
            TransactionEditorSheet("EUR", emptyList(), expenseSets = emptyList(), accounts = emptyList(),
                existing = existing, onDismiss = close, onSave = { onSave(it); close() })
        }
    }

    private fun reopen() { compose.runOnIdle { visible = true }; compose.waitForIdle() }
    private fun close() { compose.onNodeWithContentDescription("Close and keep draft").performClick(); compose.waitForIdle() }

    /** The amount is the first box a person can type in on every entry form. */
    private fun amount() = compose.onAllNodes(hasSetTextAction()).onFirst()
    private fun assertAmount(text: String) { amount().assert(SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(text))) }

    @Test fun closingKeepsTypedInputAndSavingStartsFresh() {
        var saved: TransactionDraft? = null
        transaction(onSave = { saved = it })
        compose.onNodeWithText("Income").performClick()
        amount().performTextInput("42.50")
        close()
        reopen()
        assertAmount("42.50")
        compose.onNodeWithText("Save", substring = true).performClick()
        compose.runOnIdle { assertEquals(4250L, saved?.amountMinor); assertEquals(TransactionType.INCOME, saved?.type) }
        reopen()
        assertAmount("")
        compose.onNodeWithText("Save").assertIsNotEnabled()
    }

    @Test fun backClosesTheFormAndKeepsTheDraft() {
        transaction()
        amount().performTextInput("17.25")
        Espresso.closeSoftKeyboard()
        Espresso.pressBack()
        compose.waitUntil(5_000) { !visible }
        reopen()
        compose.onNodeWithText("New transaction").assertIsDisplayed()
        assertAmount("17.25")
    }

    @Test fun clearCanBeUndoneAndOtherwiseStaysCleared() {
        transaction()
        amount().performTextInput("81.2")
        compose.onNodeWithText("Clear").performClick()
        assertAmount("")
        compose.onNodeWithText("Undo").performClick()
        assertAmount("81.2")
        compose.onNodeWithText("Clear").performClick()
        close()
        reopen()
        assertAmount("")
        compose.onNodeWithText("Save").assertIsNotEnabled()
    }

    @Test fun editResetRestoresSavedValuesInsteadOfChangingLedger() {
        val existing = Transaction("edit-1", 4250L, TransactionType.EXPENSE, "Other", "bank", 20000)
        transaction(existing)
        amount().performTextReplacement("99")
        compose.onNodeWithText("Reset").performClick()
        assertAmount("42.50")
        assertEquals(4250L, existing.amountMinor)
    }

    @Test fun transferKeepsItsUnfinishedAmount() {
        form { TransferDialog(emptyList(), onDismiss = it, onSave = { _, _, _, _, _, _ -> }) }
        amount().performTextInput("12.")
        close()
        reopen()
        assertAmount("12.")
    }

    @Test fun sharedGroupsKeepSeparateDrafts() {
        val first = FriendGroup("g1", "Trip", listOf("You", "Alex"))
        var group by mutableStateOf(first)
        form { SharedEntryEditorSheet(group, emptyList(), onDismiss = it, onSave = {}) }
        compose.onNodeWithText("Dinner").performScrollTo().performTextInput("Pizza in group one")
        close()
        compose.runOnIdle { group = FriendGroup("g2", "Other trip", listOf("You", "Sam")) }
        reopen()
        compose.onNodeWithText("Pizza in group one").assertDoesNotExist()
        compose.onNodeWithText("Dinner").performScrollTo().performTextInput("Lunch in group two")
        close()
        compose.runOnIdle { group = first }
        reopen()
        compose.onNodeWithText("Pizza in group one").assertExists()
    }

    @Test fun loanKeepsLenderAndUnfinishedAmount() {
        form { LoanEditorSheet("EUR", emptyList(), onDismiss = it, onSave = {}) }
        amount().performTextInput("1200.")
        compose.onNodeWithText("Friend, lender or bank").performScrollTo().performTextInput("My lender")
        close()
        reopen()
        assertAmount("1200.")
        compose.onNodeWithText("My lender").assertExists()
    }

    @Test fun scheduleKeepsNameAndAmount() {
        form { ScheduledPaymentEditorSheet("EUR", emptyList(), emptyList(), onDismiss = it, onSave = {}) }
        amount().performTextInput("28.50")
        compose.onNodeWithText("Internet bill").performScrollTo().performTextInput("Broadband")
        close()
        reopen()
        assertAmount("28.50")
        compose.onNodeWithText("Broadband").assertExists()
    }

    @Test fun everyBoxHasANameForScreenReaders() {
        form { LoanEditorSheet("EUR", emptyList(), onDismiss = it, onSave = {}) }
        compose.onNodeWithContentDescription("Amount in EUR").assertIsDisplayed()
        val boxes = compose.onAllNodes(hasSetTextAction())
        assertTrue(boxes.fetchSemanticsNodes().size > 1)
        boxes.assertAll(SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription))
    }

    @Test fun headerAndSaveStayReachableWhileTyping() {
        transaction()
        amount().performClick().performTextInput("9.99")
        compose.onNodeWithText("Clear").assertIsDisplayed()
        compose.onNodeWithContentDescription("Close and keep draft").assertIsDisplayed()
        compose.onNodeWithText("Save", substring = true).assertIsDisplayed().assertIsEnabled()
    }
}
