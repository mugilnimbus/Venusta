package com.venusta.app.phone

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.AnnotatedString
import com.venusta.app.data.FinanceState
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionType
import com.venusta.app.ui.LocalEntryDraftStore
import com.venusta.app.ui.entry.EntryDraftStore
import com.venusta.app.ui.entry.LoanEditorSheet
import com.venusta.app.ui.entry.TransactionDraft
import com.venusta.app.ui.entry.TransactionEditorSheet
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Made-up forms only: nothing is saved to the ledger of the installed app. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h914dp-xxhdpi")
class EntryFormTest {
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

    @Test fun everyBoxHasANameForScreenReaders() {
        form { LoanEditorSheet(FinanceState(currencyCode = "EUR"), onDismiss = it, onSave = {}) }
        compose.onNodeWithContentDescription("Amount in EUR").assertIsDisplayed()
        val boxes = compose.onAllNodes(hasSetTextAction())
        assertTrue(boxes.fetchSemanticsNodes().size > 1)
        boxes.assertAll(SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription))
    }
}
