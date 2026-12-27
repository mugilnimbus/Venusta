package com.venusta.server.integration

import com.venusta.server.accounts.AccountsOverview
import com.venusta.server.dashboard.DashboardInviteResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The owner in a browser. */
internal class DashboardFlowTest : RealServer() {
    @Test fun `without the owner's sign-in every page of data is closed`() = server { client ->
        listOf("summary", "health", "inference", "setup").forEach { client.call("GET", "/v1/dashboard/admin/$it", null, 401, emptyMap()) }
        client.call("POST", "/v1/dashboard/admin/login", """{"adminKey":"wrong"}""", 401, emptyMap())
    }

    @Test fun `the owner invites a person, blocks and deletes the account`() = server { client ->
        val owner = client.ownerCookie()
        fun ask(method: String, path: String, body: String? = null, status: Int = 200) = client.call(method, "/v1/dashboard/admin/$path", body, status, owner).body()
        fun overview() = json.decodeFromString<AccountsOverview>(ask("GET", "summary"))

        val invite = json.decodeFromString<DashboardInviteResponse>(ask("POST", "registration-invites", "{}", 201))
        assertEquals(1, overview().availableInvites)
        val asha = client.register("asha", invite.code)
        assertEquals(listOf("asha"), overview().accounts.map { it.username })

        ask("POST", "users/asha/status", """{"enabled":false}""")
        client.send("GET", "/v1/me", null, asha, 401)
        ask("DELETE", "users/asha", """{"confirmation":"ash"}""", 400)
        ask("DELETE", "users/asha", """{"confirmation":"asha"}""")
        assertEquals(0, overview().accounts.size)
        ask("POST", "logout", "{}", 204)
        ask("GET", "summary", status = 401)
    }

    @Test fun `only the owner's phone hears about a missing backup`() = server { client ->
        val owner = client.register("asha"); val other = client.register("ben")
        assertTrue("BACKUP" in client.send("GET", "/v1/server/alerts", null, owner, 200))
        assertFalse("BACKUP" in client.send("GET", "/v1/server/alerts", null, other, 200))
    }
}
