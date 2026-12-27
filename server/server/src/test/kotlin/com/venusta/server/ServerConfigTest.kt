package com.venusta.server

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class ServerConfigTest {
    private val environment = mapOf("DB_PASSWORD" to "test-password", "FINANCE_ADMIN_KEY" to "test-admin-key")

    @Test fun `defaults keep bounded sessions`() {
        val config = ServerConfig.fromEnvironment(environment::get)
        assertEquals(8080, config.port)
        assertEquals(30, config.inferenceSessionIdleMinutes)
        assertEquals(3, config.inferenceMaxSessionsPerUser)
    }

    @Test fun `invalid numbers fail without printing their values`() {
        for ((name, value) in listOf("PORT" to "65536", "PORT" to "private-invalid-value",
            "INFERENCE_SESSION_IDLE_MINUTES" to "0", "INFERENCE_MAX_SESSIONS_PER_USER" to "99")) {
            val error = assertFailsWith<IllegalArgumentException> {
                ServerConfig.fromEnvironment((environment + (name to value))::get)
            }
            assertFalse(error.message.orEmpty().contains("private-invalid-value"))
        }
    }

    @Test fun `missing credentials fail closed`() {
        assertFailsWith<IllegalArgumentException> { ServerConfig.fromEnvironment(emptyMap<String, String>()::get) }
    }

    @Test fun `blank secret files are rejected`() {
        val file = Files.createTempFile("venusta-config-test-", ".txt")
        try {
            val values = environment - "DB_PASSWORD" + ("DB_PASSWORD_FILE" to file.toString())
            val error = assertFailsWith<IllegalArgumentException> { ServerConfig.fromEnvironment(values::get) }
            assertFalse(error.message.orEmpty().contains(file.toString()))
        } finally {
            Files.deleteIfExists(file)
        }
    }

    @Test fun `secret files are read and trimmed`() {
        val file = Files.createTempFile("venusta-config-test-", ".txt")
        try {
            Files.writeString(file, "test-file-password\n")
            val values = environment - "DB_PASSWORD" + ("DB_PASSWORD_FILE" to file.toString())
            assertEquals("test-file-password", ServerConfig.fromEnvironment(values::get).dbPassword)
        } finally {
            Files.deleteIfExists(file)
        }
    }
}
