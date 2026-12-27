package com.venusta.server.accounts

import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CredentialsTest {
    private val password = "x".repeat(12)

    @Test fun `a username is 3 to 64 letters, digits, dots, underscores or hyphens`() {
        listOf("asha", "a.b", "A_b-9", " asha ", "x".repeat(64)).forEach { assertTrue(isValidUsername(it), it) }
        listOf("", "ab", "x".repeat(65), "asha rao", "asha@home", "ஆஷா").forEach { assertFalse(isValidUsername(it), it) }
    }

    @Test fun `a new account needs a long password and a name`() {
        validateCredentials("asha", password, "Asha")
        assertFailsWith<IllegalArgumentException> { validateCredentials("asha", "x".repeat(11), "Asha") }
        assertFailsWith<IllegalArgumentException> { validateCredentials("asha", "x".repeat(129), "Asha") }
        assertFailsWith<IllegalArgumentException> { validateCredentials("asha", password, "  ") }
        assertFailsWith<IllegalArgumentException> { validateCredentials("asha", password, "x".repeat(81)) }
    }
}
