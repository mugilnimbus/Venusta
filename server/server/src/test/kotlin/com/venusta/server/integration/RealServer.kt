package com.venusta.server.integration

import com.venusta.server.ServerConfig
import com.venusta.server.accounts.DeleteOwnAccountRequest
import com.venusta.server.accounts.LoginRequest
import com.venusta.server.accounts.RegisterRequest
import com.venusta.server.auth.InviteResponse
import com.venusta.server.auth.TokenResponse
import com.venusta.server.changes.SyncChange
import com.venusta.server.database.execute
import com.venusta.server.groups.joinGroup
import com.venusta.server.module
import com.venusta.server.sync.SyncBootstrapResponse
import com.venusta.server.sync.SyncOperation
import com.venusta.server.sync.SyncOperationResult
import com.venusta.server.sync.SyncPullResponse
import com.venusta.server.sync.SyncPushRequest
import com.venusta.server.sync.SyncPushResponse
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.sql.Connection
import java.sql.DriverManager
import java.util.UUID
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assumptions.assumeTrue

/**
 * The whole server on a real PostgreSQL: every request goes through the routes, the sign-in check and the database.
 * `uv run scripts/check.py --server` starts a throwaway database and names it in VENUSTA_TEST_DATABASE. Without it these tests are skipped.
 */
internal abstract class RealServer {
    protected val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** Runs [test] against a server that starts on the database [url] and listens on a free port. Each test has an empty database of its own. */
    protected fun server(url: String = newDatabase(), engineUrl: String = NOTHING_THERE, test: (Browser) -> Unit) {
        val server = embeddedServer(Netty, port = 0, host = "127.0.0.1") { module(config(url, engineUrl)) }.start()
        try {
            val port = runBlocking { server.engine.resolvedConnectors().first().port }
            val client = Browser("http://127.0.0.1:$port")
            client.call("GET", "/health/ready", null, 200, emptyMap())
            test(client)
        } finally {
            server.stop(0, 1_000)
        }
    }

    /** A phone or a browser on the network. */
    protected class Browser(private val address: String) {
        private val http = HttpClient.newHttpClient()

        /** Sends one request and expects [status]. */
        fun call(method: String, path: String, body: String?, status: Int, headers: Map<String, String>): HttpResponse<String> {
            val request = HttpRequest.newBuilder(URI(address + path)).header("Content-Type", "application/json")
                .method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
            headers.forEach { (name, value) -> request.header(name, value) }
            return http.send(request.build(), HttpResponse.BodyHandlers.ofString())
                .also { assertEquals(status, it.statusCode(), "$method $path: ${it.body()}") }
        }
    }

    protected fun config(url: String, engineUrl: String = NOTHING_THERE): ServerConfig {
        val folder = Files.createTempDirectory("venusta-server").toString()
        return ServerConfig(
            port = 0, jdbcUrl = url, dbUser = "venusta", dbPassword = "test", adminKey = ADMIN_KEY, buildVersion = "test", publicServerUrl = "https://venusta.example",
            inferenceBaseUrl = engineUrl, speechBaseUrl = NOTHING_THERE, inferenceConfigDirectory = folder, inferenceModelsDirectory = folder
        )
    }

    // ---- A phone

    protected fun Browser.send(method: String, path: String, body: String?, token: TokenResponse?, status: Int): String =
        call(method, path, body, status, token?.let { mapOf("Authorization" to "Bearer ${it.accessToken}") } ?: emptyMap()).body()

    /** The cookie of an owner who signed in to the dashboard. */
    protected fun Browser.ownerCookie(): Map<String, String> {
        val answer = call("POST", "/v1/dashboard/admin/login", """{"adminKey":"$ADMIN_KEY"}""", 204, emptyMap())
        return mapOf("Cookie" to answer.headers().firstValue("Set-Cookie").get().substringBefore(';'))
    }

    /** A code that the owner makes on the server computer. */
    protected fun Browser.ownerInvite(): String =
        json.decodeFromString<InviteResponse>(call("POST", "/v1/admin/registration-invites", "{}", 201, mapOf("X-Admin-Key" to ADMIN_KEY)).body()).code

    protected fun Browser.register(name: String, invite: String? = null): TokenResponse =
        json.decodeFromString(send("POST", "/v1/auth/register", json.encodeToString(RegisterRequest(invite ?: ownerInvite(), name, name, PASSWORD)), null, 201))

    protected fun Browser.login(name: String): TokenResponse =
        json.decodeFromString(send("POST", "/v1/auth/login", json.encodeToString(LoginRequest(name, PASSWORD)), null, 200))

    protected fun Browser.push(token: TokenResponse, vararg operations: SyncOperation): List<SyncOperationResult> =
        json.decodeFromString<SyncPushResponse>(send("POST", "/v1/sync/push", json.encodeToString(SyncPushRequest(operations.toList())), token, 200)).results

    /** Pushes and expects every change to be saved. */
    protected fun Browser.save(token: TokenResponse, vararg operations: SyncOperation) =
        push(token, *operations).zip(operations).forEach { (result, sent) -> assertEquals("ACCEPTED", result.status, "${sent.entityType}: ${result.errorCode}") }

    protected fun Browser.pull(token: TokenResponse, after: Long): SyncPullResponse =
        json.decodeFromString(send("GET", "/v1/sync/pull?after=$after", null, token, 200))

    protected fun Browser.bootstrapAll(token: TokenResponse, limit: Int = 200): List<SyncChange> = buildList {
        var after = 0L
        do {
            val page = json.decodeFromString<SyncBootstrapResponse>(send("GET", "/v1/sync/bootstrap?after=$after&limit=$limit", null, token, 200))
            addAll(page.records); after = page.cursor
        } while (page.hasMore)
    }

    protected fun Browser.groupInvite(token: TokenResponse, groupId: String): String =
        json.decodeFromString<InviteResponse>(send("POST", "/v1/groups/$groupId/invites", "{}", token, 201)).code

    protected fun Browser.joinGroup(token: TokenResponse, code: String, status: Int = 200) =
        send("POST", "/v1/group-invites/accept", """{"code":"$code"}""", token, status)

    protected fun Browser.deleteAccount(token: TokenResponse, mode: String, password: String = PASSWORD, status: Int = 200) =
        send("DELETE", "/v1/me/account", json.encodeToString(DeleteOwnAccountRequest(token.user.username, password, mode)), token, status)

    // ---- Records

    protected fun newId() = UUID.randomUUID().toString()

    protected fun operation(type: String, id: String, payload: JsonElement, scopeType: String = "PERSONAL", scopeId: String = "SELF") =
        SyncOperation(newId(), type, id, "UPSERT", scopeType, scopeId, payload = payload)

    protected fun account(name: String) = newId().let { id -> operation("FINANCIAL_ACCOUNT", id, buildJsonObject { put("id", id); put("name", name); put("type", "BANK") }) }

    protected fun expense(account: SyncOperation, minor: Long) = newId().let { id ->
        operation("TRANSACTION", id, buildJsonObject {
            put("id", id); put("amountMinor", minor); put("type", "EXPENSE"); put("category", "Food"); put("account", account.entityId); put("epochDay", 20_800)
        })
    }

    protected fun group(id: String, member: String) = operation("GROUP", id, json.parseToJsonElement("""{"id":"$id","name":"Flat","members":["$member"]}"""), "GROUP", id)

    protected fun groupExpense(groupId: String, minor: Long, payer: TokenResponse, vararg participants: TokenResponse) = newId().let { id ->
        operation("GROUP_EXPENSE", id, buildJsonObject {
            put("id", id); put("title", "Dinner"); put("amountMinor", minor); put("paidBy", payer.user.username); put("epochDay", 20_800)
            put("participants", JsonArray(participants.map { JsonPrimitive(it.user.username) })); put("paidByUserId", payer.user.id)
            put("participantUserIds", JsonArray(participants.map { JsonPrimitive(it.user.id) }))
        }, "GROUP", groupId)
    }

    // ---- The database

    protected fun connect(url: String): Connection = DriverManager.getConnection(url, "venusta", "test")
    protected fun Connection.sql(sql: String) = createStatement().use { it.execute(sql) }

    protected fun newDatabase(): String {
        val server = System.getenv("VENUSTA_TEST_DATABASE")
        assumeTrue(!server.isNullOrBlank(), "VENUSTA_TEST_DATABASE is not set")
        val name = "test_" + newId().replace("-", "")
        connect("jdbc:postgresql://$server/venusta").use { it.sql("CREATE DATABASE $name") }
        return "jdbc:postgresql://$server/$name"
    }

    protected companion object {
        val PASSWORD = listOf("Aa1", UUID.randomUUID()).joinToString("-")
        const val ADMIN_KEY = "test-admin-key-for-throwaway-databases"
        const val NOTHING_THERE = "http://127.0.0.1:9"
    }
}
