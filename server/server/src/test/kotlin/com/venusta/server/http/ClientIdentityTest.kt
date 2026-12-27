package com.venusta.server.http

import com.venusta.server.database.first
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Issues #4 and #5: identity headers count only from the Tailscale proxy. "localhost" resolves to 127.0.0.1 here. */
class ClientIdentityTest {
    private val proxy = "127.0.0.1"
    private fun headers(vararg pairs: Pair<String, String>): (String) -> String? = { name -> pairs.firstOrNull { it.first.equals(name, true) }?.second }

    @Test fun `two phones behind the proxy get their own rate-limit keys`() {
        val trusted = TrustedProxy("localhost", "owner@example.com")
        val alice = trusted.clientKey(proxy, headers(TrustedProxy.USER_LOGIN to "Alice@Example.com", TrustedProxy.FORWARDED_FOR to "100.64.0.2"))
        val bob = trusted.clientKey(proxy, headers(TrustedProxy.USER_LOGIN to "bob@example.com", TrustedProxy.FORWARDED_FOR to "100.64.0.3"))
        assertEquals("ts-user:alice@example.com", alice)
        assertTrue(alice != bob)
        // A tagged device has no login: its tailnet address is the key.
        assertEquals("ts-addr:100.64.0.9", trusted.clientKey(proxy, headers(TrustedProxy.FORWARDED_FOR to "100.64.0.9, 172.18.0.5")))
    }

    @Test fun `headers from any other address are ignored`() {
        val trusted = TrustedProxy("localhost", "owner@example.com")
        assertEquals("172.18.0.1", trusted.clientKey("172.18.0.1", headers(TrustedProxy.USER_LOGIN to "someone@example.com")))
        assertEquals("unknown", TrustedProxy(null, null).clientKey("", headers()))
    }

    @Test fun `the dashboard through Tailscale is only for the owner`() {
        val trusted = TrustedProxy("localhost", "Owner@Example.com")
        assertTrue(trusted.dashboardAllowed(proxy, headers(TrustedProxy.USER_LOGIN to "owner@example.com")))
        assertFalse(trusted.dashboardAllowed(proxy, headers(TrustedProxy.USER_LOGIN to "friend@example.com")))
        assertFalse(trusted.dashboardAllowed(proxy, headers()))
        // On the server computer itself (not through the proxy), it stays open as before.
        assertTrue(trusted.dashboardAllowed("172.18.0.1", headers()))
    }

    @Test fun `without an owner login the dashboard is closed through Tailscale`() {
        assertFalse(TrustedProxy("localhost", "").dashboardAllowed(proxy, headers(TrustedProxy.USER_LOGIN to "owner@example.com")))
    }

    @Test fun `dashboard paths are recognised`() {
        listOf("/dashboard", "/dashboard/app.js", "/v1/dashboard/admin/login").forEach { assertTrue(isDashboardPath(it), it) }
        listOf("/v1/sync/push", "/dashboards", "/v1/auth/login").forEach { assertFalse(isDashboardPath(it), it) }
    }
}
