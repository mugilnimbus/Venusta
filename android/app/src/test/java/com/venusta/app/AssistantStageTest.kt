package com.venusta.app

import org.junit.Assert.assertEquals
import org.junit.Test

class AssistantStageTest {
    @Test
    fun eachToolNamesWhatTheModelIsDoing() {
        assertEquals("Searching your entries", AssistantStage.forTool("find_activity"))
        assertEquals("Checking your records", AssistantStage.forTool("get_details"))
        assertEquals("Preparing the entry", AssistantStage.forTool("add_expense"))
        assertEquals("Preparing the entry", AssistantStage.forTool("add_shared_expense"))
        assertEquals("Preparing the change", AssistantStage.forTool("edit_entry"))
        assertEquals("Preparing the change", AssistantStage.forTool("delete_entry"))
        assertEquals("Setting the budget", AssistantStage.forTool("set_budget"))
        assertEquals("Changing the setting", AssistantStage.forTool("change_setting"))
        assertEquals("Checking your records", AssistantStage.forTool("something_new"))
    }

    @Test
    fun theServerWaitSaysTheModelIsLoading() {
        assertEquals("Loading the model", SERVER_PREPARING_LABEL)
    }
}
