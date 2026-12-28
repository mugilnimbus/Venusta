package com.venusta.server.security

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SecretsTest {
    @Test fun `a code has the asked length and no letters that look alike`() {
        val code = randomCode(200)
        assertEquals(200, code.length)
        assertTrue(code.none { it in "0O1I" })
    }
}
