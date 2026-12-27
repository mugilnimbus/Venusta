package com.venusta.server.security

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SecretsTest {
    @Test fun `tokens and codes do not repeat`() {
        assertEquals(1_000, List(1_000) { randomToken() }.toSet().size)
        assertEquals(1_000, List(1_000) { randomCode(16) }.toSet().size)
    }

    @Test fun `a code has the asked length and no letters that look alike`() {
        val code = randomCode(200)
        assertEquals(200, code.length)
        assertTrue(code.none { it in "0O1I" })
    }

    @Test fun `only the same text is equal`() {
        assertTrue(constantTimeEquals("owner-key", "owner-key"))
        assertFalse(constantTimeEquals("owner-key", "owner-kez"))
        assertFalse(constantTimeEquals("owner-key", "owner"))
    }
}
