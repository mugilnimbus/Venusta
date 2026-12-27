package com.venusta.server.security

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class PasswordsTest {
    @Test fun `a stored password checks only its own text and never holds it`() {
        val hash = Passwords.hash("a long test phrase")
        assertTrue(Passwords.verify(hash, "a long test phrase"))
        assertFalse(Passwords.verify(hash, "a long test phrasE"))
        assertFalse("a long test phrase" in hash)
    }

    @Test fun `the same password is stored differently each time`() {
        assertNotEquals(Passwords.hash("a long test phrase"), Passwords.hash("a long test phrase"))
    }
}
