package com.venusta.app

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerModelWaitTest {
    private fun status(ready: Boolean) = RemoteInferenceStatus(ready, 0, 0, 0, 0, 0, 16_384)

    @Test
    fun aReadyServerAnswersAtOnceWithoutTheWaitingLabel() = runBlocking {
        var told = 0
        val result = waitForServerModel({ status(true) }, pause = {}) { told++ }
        assertTrue(result.ready)
        assertEquals(0, told)
    }

    @Test
    fun aLoadingModelIsWaitedForAndTheLabelShowsOnce() = runBlocking {
        val answers = ArrayDeque(listOf(false, false, false, true))
        var told = 0
        var paused = 0L
        val result = waitForServerModel({ status(answers.removeFirst()) }, pause = { paused += it }) { told++ }
        assertTrue(result.ready)
        assertEquals(1, told)
        assertEquals(6_000L, paused)
    }

    @Test
    fun aModelThatNeverLoadsEndsWithAPlainMessage() = runBlocking {
        val failure = runCatching { waitForServerModel({ status(false) }, limitMs = 10_000, pause = {}) {} }.exceptionOrNull()
        assertEquals(SERVER_STILL_PREPARING, failure?.message)
    }
}
