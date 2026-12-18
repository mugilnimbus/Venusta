package com.venusta.server

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class InferenceAdminTest {
    private fun service(dir: java.nio.file.Path) =
        InferenceAdminService(dir, dir, OpenAiResponsesUpstream("http://127.0.0.1:9"), InferenceSessionRegistry(60_000, 3))

    @Test
    fun theServerStopsTheWorkerAfterTwoIdleMinutesByDefault() {
        val dir = Files.createTempDirectory("inference-admin")
        assertEquals(120, service(dir).settings().idleUnloadSeconds)
        // The engine's own sleep keeps GPU memory, so it stays off.
        assertTrue("sleep-idle-seconds = -1" in Files.readString(dir.resolve("models.ini")))
    }

    @Test
    fun settingsSavedBeforeIdleUnloadExistedGetTheDefault() {
        val dir = Files.createTempDirectory("inference-admin")
        service(dir)
        val file = dir.resolve("runtime-settings.json")
        Files.writeString(file, Files.readString(file).replace(Regex(""","?\s*"idleUnloadSeconds"\s*:\s*\d+"""), ""))
        assertEquals(120, service(dir).settings().idleUnloadSeconds)
    }

    @Test
    fun idleUnloadRefusesTooShortTimes() {
        val dir = Files.createTempDirectory("inference-admin")
        val admin = service(dir)
        assertFailsWith<IllegalArgumentException> { admin.update(admin.settings().copy(idleUnloadSeconds = 10)) }
        assertEquals(120, admin.settings().idleUnloadSeconds)
    }

    @Test
    fun theAnswerAndThinkingMustLeaveAQuarterOfTheContext() {
        val dir = Files.createTempDirectory("inference-admin")
        fun saved(settings: InferenceRuntimeSettings): Int {
            // The engine is not running here, so the update stops after it saves the checked settings.
            runCatching { service(dir).update(settings) }
            return service(dir).settings().thinkingTokens
        }
        val base = InferenceRuntimeSettings(contextTokens = 8_192, maxOutputTokens = 384, reasoningEffort = "auto")
        assertEquals(5_760, saved(base.copy(thinkingTokens = 5_760)))
        assertFailsWith<IllegalArgumentException> { service(dir).update(base.copy(thinkingTokens = 6_144)) }
        // With thinking off, the budget keeps no room.
        assertEquals(8_192, saved(base.copy(reasoningEffort = "none", thinkingTokens = 8_192)))
    }
}
