package com.venusta.app.assistant

import com.venusta.app.ai.RemoteInferenceStatus
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantStageTest {
    private fun status(ready: Boolean, loadFailed: Boolean = false) = RemoteInferenceStatus(ready, 0, 0, 0, 0, 0, 16_384, loadFailed)

    @Test fun `a loading model is waited for and the label shows once`() = runBlocking {
        val answers = ArrayDeque(listOf(false, false, false, true))
        var told = 0
        var paused = 0L
        val result = waitForServerModel({ status(answers.removeFirst()) }, pause = { paused += it }) { told++ }
        assertTrue(result.ready)
        assertEquals(1, told)
        assertEquals(6_000L, paused)
    }

    @Test fun `a failed load ends the wait at once`() = runBlocking {
        val answers = ArrayDeque(listOf(status(false), status(false), status(false, loadFailed = true)))
        var paused = 0L
        val failure = runCatching { waitForServerModel({ answers.removeFirst() }, pause = { paused += it }) {} }.exceptionOrNull()
        assertEquals(SERVER_LOAD_FAILED, failure?.message)
        assertEquals(4_000L, paused)
    }

    @Test fun `an old failure does not stop a new question`() = runBlocking {
        val answers = ArrayDeque(listOf(status(false, loadFailed = true), status(false), status(true)))
        assertTrue(waitForServerModel({ answers.removeFirst() }, pause = {}) {}.ready)
    }

    @Test fun `a model that never loads ends with a plain message`() = runBlocking {
        val failure = runCatching { waitForServerModel({ status(false) }, limitMs = 10_000, pause = {}) {} }.exceptionOrNull()
        assertEquals(SERVER_STILL_PREPARING, failure?.message)
    }
}
