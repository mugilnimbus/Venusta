package com.venusta.app.assistant

import com.venusta.app.ai.RemoteInferenceStatus
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantStageTest {
    private fun status(ready: Boolean) = RemoteInferenceStatus(ready, 0, 0, 0, 0, 0, 16_384)

    @Test fun `each tool names what the model is doing`() {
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

    @Test fun `the server wait says the model is loading`() {
        assertEquals("Loading the model", SERVER_PREPARING_LABEL)
    }

    @Test fun `a ready server answers at once without the waiting label`() = runBlocking {
        var told = 0
        val result = waitForServerModel({ status(true) }, pause = {}) { told++ }
        assertTrue(result.ready)
        assertEquals(0, told)
    }

    @Test fun `a loading model is waited for and the label shows once`() = runBlocking {
        val answers = ArrayDeque(listOf(false, false, false, true))
        var told = 0
        var paused = 0L
        val result = waitForServerModel({ status(answers.removeFirst()) }, pause = { paused += it }) { told++ }
        assertTrue(result.ready)
        assertEquals(1, told)
        assertEquals(6_000L, paused)
    }

    @Test fun `a model that never loads ends with a plain message`() = runBlocking {
        val failure = runCatching { waitForServerModel({ status(false) }, limitMs = 10_000, pause = {}) {} }.exceptionOrNull()
        assertEquals(SERVER_STILL_PREPARING, failure?.message)
    }
}
