package com.venusta.server.inference

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class EngineSettingsTest {
    @Test fun `the defaults are valid`() = assertEquals(EngineSettings(), EngineSettings().validated())

    @Test fun `the answer and thinking must leave a quarter of the context for the chat`() {
        EngineSettings(contextTokens = 4_096, maxOutputTokens = 1_024, thinkingTokens = 2_048).validated()
        assertFailsWith<IllegalArgumentException> { EngineSettings(contextTokens = 4_096, maxOutputTokens = 1_025, thinkingTokens = 2_048).validated() }
        // Without thinking its budget does not count.
        EngineSettings(contextTokens = 4_096, maxOutputTokens = 1_025, thinkingTokens = 2_048, reasoningEffort = "none").validated()
    }

    @Test fun `thinking takes its own room only when it is on`() {
        val on = EngineSettings(contextTokens = 16_384, maxOutputTokens = 384, thinkingTokens = 2_048)
        assertEquals(16_384 - 384 - 2_048, on.promptTokens)
        assertEquals(16_384 - 384, on.copy(reasoningEffort = "none").promptTokens)
    }

    @Test fun `values that the engine cannot use are refused`() {
        val good = EngineSettings()
        listOf(
            good.copy(activeModel = " "), good.copy(contextTokens = 100), good.copy(temperature = 3.0), good.copy(gpuLayers = "many"),
            good.copy(tensorSplit = "1;2"), good.copy(cacheTypeK = "q1"), good.copy(idleUnloadSeconds = 5), good.copy(microBatchSize = 4_096)
        ).forEach { settings -> assertFailsWith<IllegalArgumentException>("$settings") { settings.validated() } }
    }
}
