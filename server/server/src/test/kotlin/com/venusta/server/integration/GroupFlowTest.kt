package com.venusta.server.integration

import com.venusta.server.accounts.GuestRegisterRequest
import com.venusta.server.auth.TokenResponse
import com.venusta.server.groups.joinGroup
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.encodeToString

/** People who share a group: who sees it, who may change it, and what stays when someone leaves the server. */
internal class GroupFlowTest : RealServer() {
    private val groupId = newId()

    @Test fun `members share entries and others do not`() = server { client ->
        val asha = client.register("asha"); val ben = client.register("ben"); val eve = client.register("eve")
        client.save(asha, group(groupId, "asha"))
        val code = client.groupInvite(asha, groupId)
        client.joinGroup(ben, code)
        client.joinGroup(eve, code, status = 400) // used once

        val bill = groupExpense(groupId, 3_000, asha, asha, ben)
        client.save(asha, bill)
        assertTrue(client.bootstrapAll(ben).any { it.entityId == bill.entityId })
        assertTrue(client.bootstrapAll(eve).isEmpty())
        assertEquals("NOT_GROUP_MEMBER", client.push(eve, bill.copy(operationId = newId())).single().errorCode)
    }

    @Test fun `only an administrator renames the group or invites`() = server { client ->
        val asha = client.register("asha"); val ben = client.register("ben")
        client.save(asha, group(groupId, "asha"))
        client.joinGroup(ben, client.groupInvite(asha, groupId))
        assertEquals("NOT_GROUP_ADMIN", client.push(ben, group(groupId, "ben")).single().errorCode)
        client.send("POST", "/v1/groups/$groupId/invites", "{}", ben, 403)
    }

    @Test fun `a guest from another server uses only the group`() = server { client ->
        val asha = client.register("asha")
        client.save(asha, group(groupId, "asha"))
        val request = GuestRegisterRequest(client.groupInvite(asha, groupId), "guest", "Guest", PASSWORD)
        val guest = json.decodeFromString<TokenResponse>(client.send("POST", "/v1/auth/register-guest", json.encodeToString(request), null, 201))

        client.save(guest, groupExpense(groupId, 900, guest, guest, asha))
        assertEquals("GROUP_GUEST", client.push(guest, account("Bank")).single().errorCode)
        client.send("GET", "/v1/inference/status", null, guest, 403)
        client.send("POST", "/v1/registration-invites", "{}", guest, 403)
    }

    @Test fun `a wrong invitation creates no guest account`() = server { client ->
        val request = json.encodeToString(GuestRegisterRequest("WRONGCODE", "guest", "Guest", PASSWORD))
        client.send("POST", "/v1/auth/register-guest", request, null, 400)
        assertTrue("\"available\":true" in client.send("GET", "/v1/auth/username-availability?username=guest", null, null, 200))
    }

    /** A restore from a backup creates the database's own clean-up rules in another order than the updates did. */
    @Test fun `a deleted member leaves entries without a name, also on a restored server`() {
        val url = newDatabase()
        server(url) { client ->
            val asha = client.register("asha"); val ben = client.register("ben")
            client.save(asha, group(groupId, "asha"))
            client.joinGroup(ben, client.groupInvite(asha, groupId))
            val dinner = groupExpense(groupId, 3_000, ben, asha, ben)
            client.save(ben, dinner)
            connect(url).use {
                it.sql("ALTER TABLE device_sessions DROP CONSTRAINT device_sessions_user_id_fkey, ADD CONSTRAINT device_sessions_user_id_fkey FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE")
            }

            client.deleteAccount(ben, "PERMANENT")

            val kept = client.bootstrapAll(asha).single { it.entityId == dinner.entityId }.payload.toString()
            assertTrue("3000" in kept && "\"ben\"" !in kept, kept)
        }
    }

    @Test fun `when the administrator is deleted another member takes over`() = server { client ->
        val asha = client.register("asha"); val ben = client.register("ben")
        client.save(asha, group(groupId, "asha"))
        client.joinGroup(ben, client.groupInvite(asha, groupId))
        client.deleteAccount(asha, "PERMANENT")
        client.groupInvite(ben, groupId)
    }
}
