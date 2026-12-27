package com.venusta.server.dashboard

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class EnrollmentLinkTest {
    @Test fun `the link carries the server and the invitation, and no secret`() {
        val link = enrollmentDeepLink("https://venusta.example.ts.net", "ABCDEF234567")
        assertEquals(
            "venusta://connect?server=https%3A%2F%2Fvenusta.example.ts.net&invite=ABCDEF234567",
            link
        )
        assertTrue("password" !in link && "token" !in link)
    }

    @Test fun `the QR code is one drawing of its own`() {
        val svg = qrSvg("venusta://connect?server=https%3A%2F%2Ffinance.example.ts.net")
        assertTrue(svg.startsWith("<svg") && "<path" in svg)
    }

    @Test fun `a server address is one web address without a path`() {
        assertEquals("https://venusta.example.ts.net", normalizeServerUrl(" https://venusta.example.ts.net/ "))
        listOf("", "venusta", "ftp://venusta.example").forEach { assertFailsWith<IllegalArgumentException>(it) { normalizeServerUrl(it) } }
    }
}
