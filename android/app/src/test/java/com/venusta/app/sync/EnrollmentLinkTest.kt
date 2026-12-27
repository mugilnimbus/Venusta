package com.venusta.app.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EnrollmentLinkTest {
    @Test fun `enrollment qr prefills https server and invite`() {
        val parsed = parseVenustaLink("venusta://connect?server=https%3A%2F%2Fvenusta.example.ts.net&invite=ABCDEF234567") as EnrollmentLink
        assertEquals("https://venusta.example.ts.net", parsed.serverUrl)
        assertEquals("ABCDEF234567", parsed.inviteCode)
    }

    @Test fun `sign in qr needs only server`() {
        val parsed = parseVenustaLink("venusta://connect?server=https%3A%2F%2Ffinance.example.ts.net") as EnrollmentLink
        assertEquals("https://finance.example.ts.net", parsed.serverUrl)
        assertNull(parsed.inviteCode)
    }

    @Test fun `rejects cleartext or unrelated links`() {
        assertNull(parseVenustaLink("venusta://connect?server=http%3A%2F%2Ffinance.example.ts.net"))
        assertNull(parseVenustaLink("https://finance.example.ts.net"))
    }

    @Test fun `group qr routes to exactly one invite`() {
        val link = groupInviteDeepLink("https://finance.example.ts.net", "GROUPABC234")
        val parsed = parseVenustaLink(link) as GroupInviteLink
        assertEquals("https://finance.example.ts.net", parsed.serverUrl)
        assertEquals("GROUPABC234", parsed.inviteCode)
    }

    @Test fun `builders reject cleartext servers`() {
        assertNull(parseVenustaLink("venusta://join-group?server=http%3A%2F%2Ffinance.example.ts.net&code=GROUPABC234"))
        assertNull(parseVenustaLink("venusta://join-group?server=https%3A%2F%2Fuser%40finance.example.ts.net%2Fapi&code=GROUPABC234"))
    }
}
