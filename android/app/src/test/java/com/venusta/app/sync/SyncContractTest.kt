package com.venusta.app.sync

import com.venusta.app.data.AcceptInviteResponse
import com.venusta.app.data.AccountDeletionResponse
import com.venusta.app.data.ApiError
import com.venusta.app.data.InviteResponse
import com.venusta.app.data.SyncBootstrapResponse
import com.venusta.app.data.SyncPullResponse
import com.venusta.app.data.SyncPushRequest
import com.venusta.app.data.SyncPushResponse
import com.venusta.app.data.TokenResponse
import com.venusta.app.data.UsernameAvailabilityResponse
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Issue #7: the phone reads and writes the same sync JSON as the server (docs/protocol/README.md). */
class SyncContractTest {
    private val strict = Json { ignoreUnknownKeys = false; encodeDefaults = true; explicitNulls = true }
    private val folder = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "docs/protocol/fixtures") }.first { it.isDirectory }

    private val contracts: Map<String, KSerializer<*>> = mapOf(
        "push_request.json" to SyncPushRequest.serializer(),
        "push_response.json" to SyncPushResponse.serializer(),
        "pull_response.json" to SyncPullResponse.serializer(),
        "bootstrap_response.json" to SyncBootstrapResponse.serializer(),
        "token_response.json" to TokenResponse.serializer(),
        "invite_response.json" to InviteResponse.serializer(),
        "accept_invite_response.json" to AcceptInviteResponse.serializer(),
        "username_availability_response.json" to UsernameAvailabilityResponse.serializer(),
        "account_deletion_response.json" to AccountDeletionResponse.serializer(),
        "api_error.json" to ApiError.serializer(),
        "server_alerts_response.json" to ServerAlertsResponse.serializer()
    )

    @Test fun `every fixture has a phone type`() {
        assertEquals(folder.list { _, name -> name.endsWith(".json") }!!.toSet(), contracts.keys)
    }

    @Test fun `the phone reads and writes every fixture unchanged`() {
        contracts.forEach { (name, serializer) -> assertRoundTrip(name, serializer) }
    }

    private fun <T> assertRoundTrip(name: String, serializer: KSerializer<T>) {
        val text = File(folder, name).readText()
        val value = runCatching { strict.decodeFromString(serializer, text) }
        assertTrue("$name: ${value.exceptionOrNull()?.message}", value.isSuccess)
        assertEquals(name, strict.parseToJsonElement(text), strict.encodeToJsonElement(serializer, value.getOrThrow()))
    }
}
