package com.venusta.app

import com.venusta.app.data.expenseCategories
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A shared entry's category follows its title, and a failed search points the model at unsaved cards. */
class GroupAndCardFixesTest {
    private val cards = JSONArray().put("expense 12.00 Food, account Cash, 2026-12-16, note Lunch")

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

    @Test fun emptySearchNamesTheUnsavedCards() {
        val result = JSONObject().put("status", "OK").put("data", JSONObject().put("recordCount", 0)).toString()
        val hinted = JSONObject(AssistantTurnRunner.withUnsavedCardHint("find_activity", result, cards))
        assertTrue(hinted.getString("unsaved_cards_note").contains("note Lunch"))
        assertTrue(hinted.getString("unsaved_cards_note").contains("add tool again"))
    }

    @Test fun missingRefOnEditNamesTheUnsavedCards() {
        val result = JSONObject().put("status", "ERROR")
            .put("error", JSONObject().put("code", "NOT_FOUND").put("mistake", "No entry has ref 'x'.")).toString()
        assertTrue(JSONObject(AssistantTurnRunner.withUnsavedCardHint("edit_entry", result, cards)).has("unsaved_cards_note"))
    }

    @Test fun editWithoutARefNamesTheUnsavedCards() {
        val result = JSONObject().put("status", "ERROR")
            .put("error", JSONObject().put("code", "MISSING_ARGUMENT").put("mistake", "ref is required.")).toString()
        assertTrue(JSONObject(AssistantTurnRunner.withUnsavedCardHint("edit_entry", result, cards)).has("unsaved_cards_note"))
    }

    @Test fun searchWithResultsOrNoCardsIsUnchanged() {
        val found = JSONObject().put("status", "OK").put("data", JSONObject().put("recordCount", 2)).toString()
        assertEquals(found, AssistantTurnRunner.withUnsavedCardHint("find_activity", found, cards))
        val empty = JSONObject().put("status", "OK").put("data", JSONObject().put("recordCount", 0)).toString()
        assertEquals(empty, AssistantTurnRunner.withUnsavedCardHint("find_activity", empty, null))
        assertFalse(JSONObject(AssistantTurnRunner.withUnsavedCardHint("find_activity", empty, JSONArray())).has("unsaved_cards_note"))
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
