package com.venusta.server.http

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class RequestIdsTest {
    @Test fun `a safe request ID is kept and anything else is replaced`() {
        assertEquals("phone-1234abcd", requestIdFor("phone-1234abcd"))
        listOf(null, "", "short", "has space in it 123", "x".repeat(65), "evil\nlevel=ERROR").forEach {
            assertTrue(requestIdFor(it).matches(Regex("[0-9a-f-]{36}")), "$it")
        }
    }

    @Test fun `a log value cannot add another field`() {
        assertEquals("a_level_ERROR_b", logValue("a level=ERROR\"b"))
    }
}
