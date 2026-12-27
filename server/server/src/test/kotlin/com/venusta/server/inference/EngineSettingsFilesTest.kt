package com.venusta.server.inference

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EngineSettingsFilesTest {
    private val config: Path = Files.createTempDirectory("engine-config")
    private val models: Path = Files.createTempDirectory("engine-models")
    private val files = EngineSettingsFiles(config, models)

    @Test fun `saved settings come back`() {
        val settings = EngineSettings(contextTokens = 8_192, tensorSplit = "3,1")
        files.save(settings)
        assertEquals(settings, files.load())
    }

    @Test fun `missing or damaged settings become the defaults, and older ones keep their values`() {
        assertEquals(EngineSettings(), files.load())
        Files.writeString(config.resolve("runtime-settings.json"), "{ half a fi")
        assertEquals(EngineSettings(), files.load())
        // Saved by a server that did not know the later settings.
        Files.writeString(config.resolve("runtime-settings.json"), """{"contextTokens":8192}""")
        assertEquals(EngineSettings(contextTokens = 8_192), files.load())
    }

    @Test fun `the engine starts with the shared settings and the chosen local model`() {
        Files.writeString(models.resolve("My Model.gguf"), ""); Files.writeString(models.resolve("other.gguf"), ""); Files.writeString(models.resolve("notes.txt"), "")
        files.save(EngineSettings(activeModel = "my-model", contextTokens = 8_192))
        val preset = Files.readString(config.resolve("models.ini"))
        assertTrue("ctx-size = 8192" in preset)
        assertTrue("[my-model]\nmodel = /models/My Model.gguf\nload-on-startup = true" in preset)
        assertTrue("[other]\nmodel = /models/other.gguf\nload-on-startup = false" in preset)
        assertFalse("notes" in preset)
    }
}
