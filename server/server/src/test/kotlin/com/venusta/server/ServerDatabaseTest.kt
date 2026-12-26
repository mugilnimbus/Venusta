package com.venusta.server

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The whole server on a real PostgreSQL: every request goes through the routes, the sign-in check and the database.
 * `uv run scripts/check.py --server` starts a throwaway database and names it in VENUSTA_TEST_DATABASE. Without it the tests are skipped.
 */
class ServerDatabaseTest {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    // ---------------------------------------------------------------- Phone and server

    @Test fun `the server accepts every kind of record that the phone uploads and returns it unchanged`() = server { client ->
        val phone = client.register("asha")
        val upload = json.decodeFromString<SyncPushRequest>(File(protocol, "ledger_upload.json").readText()).operations
        val results = client.push(phone, upload)
        results.zip(upload).forEach { (result, sent) -> assertEquals("ACCEPTED", result.status, "${sent.entityType}: ${result.errorCode}") }

        val restored = client.bootstrapAll(client.login("asha"), limit = 5)
        assertEquals(restored.size, restored.distinctBy { it.entityType + it.entityId }.size, "a page repeated a record")
        val byKey = restored.associateBy { it.entityType to it.entityId }
        upload.forEach { sent -> assertEquals(sent.payload, byKey[sent.entityType to sent.entityId]?.payload, "${sent.entityType} came back changed") }
    }

    @Test fun `a second phone gets edits and deletes`() = server { client ->
        val first = client.register("asha"); val second = client.login("asha")
        val account = account("Bank"); val lunch = expense(account, 1_200)
        client.push(first, listOf(account, lunch)).forEach { assertEquals("ACCEPTED", it.status) }
        val start = client.pull(second, 0)
        assertEquals(setOf(account.entityId, lunch.entityId), start.changes.map { it.entityId }.toSet())

        val edited = lunch.copy(operationId = newId(), baseVersion = 1, payload = lunch.payload.with("amountMinor", 1_500))
        assertEquals("ACCEPTED", client.push(first, listOf(edited)).single().status)
        val afterEdit = client.pull(second, start.nextCursor)
        assertEquals(JsonPrimitive(1_500), (afterEdit.changes.single().payload as JsonObject)["amountMinor"])

        val delete = edited.copy(operationId = newId(), action = "DELETE", baseVersion = 2, payload = null)
        assertEquals("ACCEPTED", client.push(first, listOf(delete)).single().status)
        assertEquals("DELETE", client.pull(second, afterEdit.nextCursor).changes.single().action)
    }

    @Test fun `a change sent twice counts once and an old version is a conflict`() = server { client ->
        val token = client.register("asha")
        val account = account("Bank"); val lunch = expense(account, 1_200)
        client.push(token, listOf(account, lunch))
        // The answer was lost, so the phone sends the same change again.
        assertEquals("DUPLICATE", client.push(token, listOf(lunch)).single().status)
        assertEquals(2, client.pull(token, 0).changes.size)

        client.push(token, listOf(lunch.copy(operationId = newId(), baseVersion = 1, payload = lunch.payload.with("amountMinor", 1_500))))
        val stale = client.push(token, listOf(lunch.copy(operationId = newId(), baseVersion = 1, payload = lunch.payload.with("amountMinor", 9_900)))).single()
        assertEquals("CONFLICT", stale.status)
        assertEquals(JsonPrimitive(1_500), (stale.authoritativePayload as JsonObject)["amountMinor"])
    }

    @Test fun `one bad change saves nothing of its batch`() = server { client ->
        val token = client.register("asha")
        val account = account("Bank")
        val results = client.push(token, listOf(account, expense(account, 1_200), expense(account, -5)))
        assertEquals(listOf("BATCH_ROLLED_BACK", "BATCH_ROLLED_BACK", "INVALID_CHANGE"), results.map { it.errorCode })
        assertTrue(client.pull(token, 0).changes.isEmpty())
    }

    // ---------------------------------------------------------------- Who sees what

    @Test fun `another user never sees or changes personal records`() = server { client ->
        val asha = client.register("asha"); val ben = client.register("ben")
        val account = account("Bank")
        client.push(asha, listOf(account))
        assertTrue(client.pull(ben, 0).changes.isEmpty())
        assertTrue(client.bootstrapAll(ben).isEmpty())
        val foreign = account.copy(operationId = newId(), scopeId = asha.user.id)
        assertEquals("REJECTED", client.push(ben, listOf(foreign)).single().status)
    }

    @Test fun `group members share entries and others do not`() = server { client ->
        val asha = client.register("asha"); val ben = client.register("ben"); val eve = client.register("eve")
        val groupId = newId()
        val group = operation("GROUP", groupId, buildJsonObject { put("id", groupId); put("name", "Flat"); put("members", json.parseToJsonElement("""["Asha"]""")) }, "GROUP", groupId)
        assertEquals("ACCEPTED", client.push(asha, listOf(group)).single().status)

        val invite = json.decodeFromString<InviteResponse>(client.send(HttpMethod.Post, "/v1/groups/$groupId/invites", "{}", asha, 201))
        client.send(HttpMethod.Post, "/v1/group-invites/accept", """{"code":"${invite.code}"}""", ben, 200)
        client.send(HttpMethod.Post, "/v1/group-invites/accept", """{"code":"${invite.code}"}""", eve, 400)

        val power = newId()
        val bill = operation("GROUP_EXPENSE", power, json.parseToJsonElement(
            """{"id":"$power","title":"Electricity","amountMinor":3000,"paidBy":"Asha","participants":["Asha","Ben"],"epochDay":20800,"paidByUserId":"${asha.user.id}","participantUserIds":["${asha.user.id}","${ben.user.id}"]}"""
        ), "GROUP", groupId)
        assertEquals("ACCEPTED", client.push(asha, listOf(bill)).single().status)
        assertTrue(client.bootstrapAll(ben).any { it.entityId == power })
        assertTrue(client.bootstrapAll(eve).isEmpty())
        assertEquals("NOT_GROUP_MEMBER", client.push(eve, listOf(bill.copy(operationId = newId()))).single().errorCode)
    }

    @Test fun `sign-in needs the right password and a live session`() = server { client ->
        val token = client.register("asha")
        client.send(HttpMethod.Post, "/v1/auth/login", """{"username":"asha","password":"not-the-password"}""", null, 401)
        client.send(HttpMethod.Get, "/v1/sync/pull", null, null, 401)

        val renewed = json.decodeFromString<TokenResponse>(client.send(HttpMethod.Post, "/v1/auth/refresh", """{"refreshToken":"${token.refreshToken}"}""", null, 200))
        client.send(HttpMethod.Get, "/v1/me", null, token, 401)
        client.send(HttpMethod.Post, "/v1/auth/refresh", """{"refreshToken":"${token.refreshToken}"}""", null, 401)
        client.send(HttpMethod.Post, "/v1/auth/logout", "{}", renewed, 204)
        client.send(HttpMethod.Get, "/v1/me", null, renewed, 401)
    }

    // ---------------------------------------------------------------- Server update

    @Test fun `an update keeps the accounts of the first database version`() {
        val url = newDatabase()
        val user = UUID.randomUUID()
        connect(url).use { old ->
            val first = migration("001_initial_schema.sql")
            old.sql("CREATE TABLE schema_migrations(version INTEGER PRIMARY KEY, checksum TEXT NOT NULL, applied_at TIMESTAMPTZ NOT NULL DEFAULT now())")
            first.split(Regex(";\\s*(?:\\r?\\n|$)")).map(String::trim).filter(String::isNotBlank).forEach { old.sql(it) }
            old.sql("INSERT INTO schema_migrations(version,checksum) VALUES (1,'${sha256(first)}')")
            old.sql("INSERT INTO users(id,username,display_name,password_hash) VALUES ('$user','asha','Asha','${Passwords.hash(PASSWORD)}')")
        }
        // The second start finds an updated database and must change nothing.
        repeat(2) { server(url) { client -> assertEquals(user.toString(), client.login("asha").user.id) } }
    }

    @Test fun `a server refuses a database whose update steps differ`() {
        val url = newDatabase()
        Database(config(url)).close()
        connect(url).use { it.sql("UPDATE schema_migrations SET checksum='changed' WHERE version=2") }
        assertFailsWith<IllegalStateException> { Database(config(url)) }
    }

    // ---------------------------------------------------------------- Helpers

    // A restore from a backup creates the database's own clean-up rules in another order than the updates did.
    @Test fun `a person who shares a group can be deleted on a restored server and the group keeps its entries`() {
        val url = newDatabase()
        server(url) { client ->
            val asha = client.register("asha"); val ben = client.register("ben")
            val groupId = newId()
            client.push(asha, listOf(operation("GROUP", groupId, json.parseToJsonElement("""{"id":"$groupId","name":"Flat","members":["asha"]}"""), "GROUP", groupId)))
            val invite = json.decodeFromString<InviteResponse>(client.send(HttpMethod.Post, "/v1/groups/$groupId/invites", "{}", asha, 201))
            client.send(HttpMethod.Post, "/v1/group-invites/accept", """{"code":"${invite.code}"}""", ben, 200)
            val dinner = newId()
            val entry = json.parseToJsonElement("""{"id":"$dinner","title":"Dinner","amountMinor":3000,"paidBy":"ben","participants":["asha","ben"],"epochDay":20800}""")
            assertEquals("ACCEPTED", client.push(ben, listOf(operation("GROUP_EXPENSE", dinner, entry, "GROUP", groupId))).single().status)
            connect(url).use {
                it.sql("ALTER TABLE device_sessions DROP CONSTRAINT device_sessions_user_id_fkey, ADD CONSTRAINT device_sessions_user_id_fkey FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE")
            }

            client.send(HttpMethod.Delete, "/v1/me/account", json.encodeToString(DeleteOwnAccountRequest("ben", PASSWORD, "PERMANENT")), ben, 200)

            val kept = client.bootstrapAll(asha).single { it.entityId == dinner }.payload.toString()
            assertTrue("3000" in kept && "\"ben\"" !in kept, kept)
        }
    }

    private fun server(url: String = newDatabase(), test: suspend (HttpClient) -> Unit) = testApplication {
        application { module(config(url)) }
        client.send(HttpMethod.Get, "/health/ready", null, null, 200)
        test(client)
    }

    private fun config(url: String) = ServerConfig(
        port = 0, jdbcUrl = url, dbUser = "venusta", dbPassword = "test", adminKey = ADMIN_KEY, buildVersion = "test", publicServerUrl = "",
        inferenceBaseUrl = "http://127.0.0.1:9", speechBaseUrl = "http://127.0.0.1:9"
    )

    private suspend fun HttpClient.send(method: HttpMethod, path: String, body: String?, token: TokenResponse?, status: Int): String {
        val response = request(path) {
            this.method = method
            header("X-Admin-Key", ADMIN_KEY)
            if (token != null) header("Authorization", "Bearer ${token.accessToken}")
            if (body != null) { contentType(ContentType.Application.Json); setBody(body) }
        }
        val text = response.bodyAsText()
        assertEquals(status, response.status.value, "$method $path: $text")
        return text
    }

    private suspend fun HttpClient.register(name: String): TokenResponse {
        val invite = json.decodeFromString<InviteResponse>(send(HttpMethod.Post, "/v1/admin/registration-invites", "{}", null, 201))
        return json.decodeFromString(send(HttpMethod.Post, "/v1/auth/register", json.encodeToString(RegisterRequest(invite.code, name, name, PASSWORD)), null, 201))
    }

    private suspend fun HttpClient.login(name: String): TokenResponse =
        json.decodeFromString(send(HttpMethod.Post, "/v1/auth/login", json.encodeToString(LoginRequest(name, PASSWORD)), null, 200))

    private suspend fun HttpClient.push(token: TokenResponse, operations: List<SyncOperation>): List<SyncOperationResult> =
        json.decodeFromString<SyncPushResponse>(send(HttpMethod.Post, "/v1/sync/push", json.encodeToString(SyncPushRequest(operations)), token, 200)).results

    private suspend fun HttpClient.pull(token: TokenResponse, after: Long): SyncPullResponse =
        json.decodeFromString(send(HttpMethod.Get, "/v1/sync/pull?after=$after", null, token, 200))

    private suspend fun HttpClient.bootstrapAll(token: TokenResponse, limit: Int = 200): List<SyncChange> = buildList {
        var after = 0L
        do {
            val page = json.decodeFromString<SyncBootstrapResponse>(send(HttpMethod.Get, "/v1/sync/bootstrap?after=$after&limit=$limit", null, token, 200))
            addAll(page.records); after = page.cursor
        } while (page.hasMore)
    }

    private fun operation(type: String, id: String, payload: JsonElement, scopeType: String = "PERSONAL", scopeId: String = "SELF") =
        SyncOperation(newId(), type, id, "UPSERT", scopeType, scopeId, payload = payload)

    private fun account(name: String) = newId().let { id -> operation("FINANCIAL_ACCOUNT", id, buildJsonObject { put("id", id); put("name", name); put("type", "BANK") }) }

    private fun expense(account: SyncOperation, minor: Long) = newId().let { id ->
        operation("TRANSACTION", id, buildJsonObject {
            put("id", id); put("amountMinor", minor); put("type", "EXPENSE"); put("category", "Food"); put("account", account.entityId); put("epochDay", 20_800)
        })
    }

    private fun JsonElement?.with(field: String, value: Long) = JsonObject((this as JsonObject) + (field to JsonPrimitive(value)))
    private fun newId() = UUID.randomUUID().toString()
    private fun migration(name: String) = assertNotNull(javaClass.classLoader.getResource("db/migration/$name")).readText()
    private fun connect(url: String): Connection = DriverManager.getConnection(url, "venusta", "test")
    private fun Connection.sql(sql: String) = createStatement().use { it.execute(sql) }

    /** An empty database of its own for each test. */
    private fun newDatabase(): String {
        val server = System.getenv("VENUSTA_TEST_DATABASE")
        assumeTrue(!server.isNullOrBlank(), "VENUSTA_TEST_DATABASE is not set")
        val name = "test_" + newId().replace("-", "")
        connect("jdbc:postgresql://$server/venusta").use { it.sql("CREATE DATABASE $name") }
        return "jdbc:postgresql://$server/$name"
    }

    private companion object {
        val PASSWORD = listOf("Aa1", UUID.randomUUID()).joinToString("-")
        const val ADMIN_KEY = "test-admin-key-for-throwaway-databases"
        val protocol = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "docs/protocol") }.first { it.isDirectory }
    }
}
