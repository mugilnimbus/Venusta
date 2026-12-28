package com.venusta.server.accounts

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CredentialsTest {

    @Test fun `a username is 3 to 64 letters, digits, dots, underscores or hyphens`() {
        listOf("asha", "a.b", "A_b-9", " asha ", "x".repeat(64)).forEach { assertTrue(isValidUsername(it), it) }
        listOf("", "ab", "x".repeat(65), "asha rao", "asha@home", "ஆஷா").forEach { assertFalse(isValidUsername(it), it) }
    }
}
