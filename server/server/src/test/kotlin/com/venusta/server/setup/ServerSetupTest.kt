package com.venusta.server.setup

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ServerSetupTest {
    private val hostWithAi = mapOf("PHONE_ACCESS" to "host", "SERVER_AI" to "on", "BACKUP_RETENTION_DAYS" to "30")
    private fun service(env: Map<String, String> = hostWithAi) =
        ServerSetupService(Files.createTempDirectory("setup"), env::get)

    @Test fun `the dashboard shows the choices that setup made`() {
        val current = service().current()
        assertEquals(SetupChoices("host", serverAi = true, backupDays = 30), current)
        assertEquals(setOf("e4b", "12b", "26b"), service().catalog.map { it.key }.toSet())
    }

    @Test fun `moving to the Tailscale container explains the download and the new sign-in`() {
        val state = service().plan(SetupPlanRequest(SetupChoices("container", true, 30), save = false))
        val text = state.changes.joinToString(" ")
        assertTrue("pulls the Tailscale image" in text)
        assertTrue("sign in again" in text)
    }

    @Test fun `a model download says its size and the saved plan waits for setup`() {
        val setup = service()
        val state = setup.plan(SetupPlanRequest(SetupChoices("host", true, 30, downloadModel = "26b")))
        assertTrue(state.changes.single().contains("14.4 GB"))
        assertEquals("26b", setup.state().planned?.downloadModel)
        assertEquals(ServerSetupService.COMMAND, state.command)
        assertNull(setup.clear().planned)
    }

    @Test fun `turning server AI off keeps the models, and a plan without a change is cleared`() {
        val setup = service()
        val off = setup.plan(SetupPlanRequest(SetupChoices("host", false, 30)))
        assertTrue("Model files stay" in off.changes.single())
        assertNull(setup.plan(SetupPlanRequest(SetupChoices("host", true, 30))).planned)
    }

    @Test fun `choices that setup cannot make are refused`() {
        assertFailsWith<IllegalArgumentException> { service().plan(SetupPlanRequest(SetupChoices("wifi", true, 30))) }
        assertFailsWith<IllegalArgumentException> { service().plan(SetupPlanRequest(SetupChoices("host", true, 30, "70b"))) }
        assertFailsWith<IllegalArgumentException> { service().plan(SetupPlanRequest(SetupChoices("host", false, 30, "e4b"))) }
    }
}
