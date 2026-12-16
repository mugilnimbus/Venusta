package com.venusta.app

import com.venusta.app.data.expenseCategories
import com.venusta.app.eval.EvalLedger
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A shared entry's category follows its title, and the model hears what happened to its cards. */
class GroupAndCardFixesTest {
    private val tools = FinanceAssistantTools({ EvalLedger.state }, { EvalLedger.today })
    private val lunch = AssistantEntryDraft(
        source = AssistantEntrySource.CHAT, type = com.venusta.app.data.TransactionType.EXPENSE, amountMinor = 1_200, category = "Food",
        accountId = "cash", accountName = "Cash", date = java.time.LocalDate.of(2026, 12, 16), note = "Lunch"
    )

    @Test fun electricityTitleIsBills() {
        assertEquals("Bills", InvoiceIntelligence.categoryForTitle("Electricity", expenseCategories))
    }

    @Test fun groceriesTitleIsFood() {
        assertEquals("Food", InvoiceIntelligence.categoryForTitle("Groceries", expenseCategories))
    }

    @Test fun unknownTitleLeavesTheCategoryAlone() {
        assertNull(InvoiceIntelligence.categoryForTitle("Flat share deposit", expenseCategories))
        assertNull(InvoiceIntelligence.categoryForTitle("", expenseCategories))
    }

    @Test fun aProposedCardSaysItIsNotInTheLedger() {
        val result = JSONObject(tools.execute("eval", "add_expense", JSONObject("""{"amount":12,"category":"Food","account":"Cash"}""")).resultJson)
        assertEquals(false, result.getBoolean("saved"))
        assertTrue(result.getString("next").contains("not in the ledger until the user taps Save"))
        assertTrue(result.getString("next").contains("the new card replaces it"))
    }

    @Test fun savedAndCancelledCardsReachTheNextTurn() {
        val events = listOf(AssistantAppEvents.saved(lunch, "r1"), AssistantAppEvents.cancelled(lunch))
        val request = JSONObject(assistantTurnRequest(EvalLedger.state, "HOME", EvalLedger.today, 0, null, "and coffee 3", events))
        val sent = request.getJSONArray("app_events")
        assertEquals(2, sent.length())
        assertTrue(sent.getString(0).contains("It is in the ledger now as ref r1"))
        assertTrue(sent.getString(1).contains("expense 12.00 Food, account Cash"))
        assertFalse(JSONObject(assistantTurnRequest(EvalLedger.state, "HOME", EvalLedger.today, 0, null, "hi")).has("app_events"))
    }

    @Test fun photoCardsAndUndoAreEvents() {
        assertTrue(AssistantAppEvents.photoCard(lunch).contains("invoice photo"))
        assertTrue(AssistantAppEvents.replaced(lunch).contains("without saving"))
        assertTrue(AssistantAppEvents.undone("Saved lunch").endsWith("Saved lunch"))
    }

    @Test fun headerDoesNotGuessTheServerModel() {
        val state = AssistantUiState(remoteConfigured = true, telemetry = AssistantSessionTelemetry(
            modelId = "gemma-4-26b-a4b-it-qat-q4_0", backend = "Private server · OpenAI Responses"))
        // The relay hides the model name; the app's own default id must not appear as the server's model.
        assertEquals("Your server", state.engineLine())
    }

    @Test fun headerNamesThePhoneModel() {
        val state = AssistantUiState(runtimeInstalled = true, telemetry = AssistantSessionTelemetry(modelName = "Gemma 4 E2B", backend = "GPU"))
        assertEquals("This phone · Gemma 4 E2B", state.engineLine())
    }

    @Test fun headerBeforeTheFirstReplyFollowsTheSetting() {
        assertEquals("Not set up", AssistantUiState().engineLine())
        assertEquals("Your server, or this phone when it is offline", AssistantUiState(runtimeInstalled = true, remoteConfigured = true).engineLine())
    }
}
