package com.venusta.server.dashboard

import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DashboardAccessTest {
    @Test fun `a launch link signs the owner in once`() {
        val access = DashboardAccess("owner-secret")
        assertNull(access.createLaunchToken("wrong"))
        val launch = assertNotNull(access.createLaunchToken("owner-secret"))
        val session = assertNotNull(access.redeemLaunchToken(launch))
        assertNull(access.redeemLaunchToken(launch))
        assertTrue(access.isAuthenticated(session))
        access.logout(session)
        assertTrue(!access.isAuthenticated(session))
    }

    @Test fun `the cookie is secure except on the server computer itself`() {
        val publicUrl = "https://venusta.example.ts.net"
        assertTrue(!adminCookieRequiresSecure("127.0.0.1", publicUrl))
        assertTrue(!adminCookieRequiresSecure("localhost", publicUrl))
        assertTrue(adminCookieRequiresSecure("venusta.example.ts.net", publicUrl))
    }

    @Test fun `only the administrator key signs in`() {
        val access = DashboardAccess("owner-secret")
        assertNull(access.login("wrong"))
        assertTrue(access.isAuthenticated(access.login("owner-secret")))
        assertTrue(!access.isAuthenticated(null) && !access.isAuthenticated("made-up"))
    }
}
