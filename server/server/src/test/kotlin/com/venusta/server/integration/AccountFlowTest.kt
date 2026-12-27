package com.venusta.server.integration

import com.venusta.server.accounts.LoginRequest
import com.venusta.server.accounts.RegisterRequest
import com.venusta.server.auth.TokenResponse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.encodeToString

/** From the first invitation to the deleted account. */
internal class AccountFlowTest : RealServer() {
    @Test fun `an account needs an unused invitation and a free name`() = server { client ->
        val code = client.ownerInvite()
        client.register("asha", code)
        fun refused(invite: String, name: String) = client.send("POST", "/v1/auth/register", json.encodeToString(RegisterRequest(invite, name, name, PASSWORD)), null, 400)
        refused(code, "ben")
        refused("WRONGCODE", "ben")
        val second = client.ownerInvite()
        refused(second, "asha")
        // The refused try did not use up the invitation.
        client.register("ben", second)
    }

    @Test fun `a user can invite five people a day`() = server { client ->
        val asha = client.register("asha")
        repeat(5) { client.send("POST", "/v1/registration-invites", "{}", asha, 201) }
        client.send("POST", "/v1/registration-invites", "{}", asha, 429)
    }

    @Test fun `sign-in needs the right password and a live session`() = server { client ->
        val token = client.register("asha")
        client.send("POST", "/v1/auth/login", """{"username":"asha","password":"not-the-password"}""", null, 401)
        client.send("GET", "/v1/sync/pull", null, null, 401)

        val renewed = json.decodeFromString<TokenResponse>(client.send("POST", "/v1/auth/refresh", """{"refreshToken":"${token.refreshToken}"}""", null, 200))
        client.send("GET", "/v1/me", null, token, 401)
        client.send("POST", "/v1/auth/refresh", """{"refreshToken":"${token.refreshToken}"}""", null, 401)
        client.send("POST", "/v1/auth/logout", "{}", renewed, 204)
        client.send("GET", "/v1/me", null, renewed, 401)
    }

    @Test fun `a new name reaches the next sign-in`() = server { client ->
        client.send("POST", "/v1/me/profile", """{"displayName":"Asha Rao"}""", client.register("asha"), 200)
        assertEquals("Asha Rao", client.login("asha").user.displayName)
    }

    @Test fun `an account in the Trash is signed out and can come back`() = server { client ->
        val asha = client.register("asha")
        client.save(asha, account("Bank"))
        client.deleteAccount(asha, "TRASH", password = "not-the-password", status = 403)
        client.deleteAccount(asha, "TRASH")
        client.send("GET", "/v1/me", null, asha, 401)
        client.send("POST", "/v1/auth/login", json.encodeToString(LoginRequest("asha", PASSWORD)), null, 401)

        val owner = client.ownerCookie()
        client.call("POST", "/v1/dashboard/admin/users/asha/status", """{"enabled":true}""", 200, owner)
        assertEquals(1, client.bootstrapAll(client.login("asha")).size)
    }

    @Test fun `an account whose time in the Trash is over is gone at the next start`() {
        val url = newDatabase()
        server(url) { client -> client.deleteAccount(client.register("asha"), "TRASH") }
        connect(url).use { it.sql("UPDATE users SET purge_after=now()-interval '1 day'") }
        server(url) { client -> client.register("asha") }
    }

    @Test fun `a deleted account takes its records with it`() {
        val url = newDatabase()
        server(url) { client ->
            val asha = client.register("asha")
            client.save(asha, account("Bank"))
            client.deleteAccount(asha, "PERMANENT")
        }
        connect(url).use { database ->
            listOf("users", "device_sessions", "sync_entities", "change_log", "audit_events").forEach { table ->
                database.createStatement().use { it.executeQuery("SELECT count(*) FROM $table").use { rows -> rows.next(); assertEquals(0, rows.getInt(1), table) } }
            }
        }
    }
}
