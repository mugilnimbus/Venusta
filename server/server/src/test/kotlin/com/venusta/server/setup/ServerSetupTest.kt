package com.venusta.server.setup

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ServerSetupTest {
    private val hostWithAi = mapOf("PHONE_ACCESS" to "host", "SERVER_AI" to "on", "BACKUP_RETENTION_DAYS" to "30")
    private fun service(env: Map<String, String> = hostWithAi) =
        ServerSetupService(Files.createTempDirectory("setup"), env::get)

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
