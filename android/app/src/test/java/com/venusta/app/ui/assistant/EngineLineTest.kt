package com.venusta.app.ui.assistant

import com.venusta.app.assistant.AssistantSessionTelemetry
import com.venusta.app.assistant.AssistantUiState
import com.venusta.app.assistant.engineLine
import org.junit.Assert.assertEquals
import org.junit.Test

/** The line under the title of the chat: which model answers, and where. */
class EngineLineTest {
    @Test fun `header does not guess the server model`() {
        val state = AssistantUiState(remoteConfigured = true, telemetry = AssistantSessionTelemetry(
            modelId = "gemma-4-26b-a4b-it-qat-q4_0", backend = "Private server · OpenAI Responses"))
        // The relay hides the model name; the app's own default id must not appear as the server's model.
        assertEquals("Your server", state.engineLine())
    }

    @Test fun `header names the phone model`() {
        val state = AssistantUiState(runtimeInstalled = true, telemetry = AssistantSessionTelemetry(modelName = "Gemma 4 E2B", backend = "GPU"))
        assertEquals("This phone · Gemma 4 E2B", state.engineLine())
    }

    @Test fun `header before the first reply follows the setting`() {
        assertEquals("Not set up", AssistantUiState().engineLine())
        assertEquals("Your server, or this phone when it is offline", AssistantUiState(runtimeInstalled = true, remoteConfigured = true).engineLine())
    }
}
