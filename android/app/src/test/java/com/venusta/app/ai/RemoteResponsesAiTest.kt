package com.venusta.app.ai

import com.venusta.app.sync.ApiException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class RemoteResponsesAiTest {
    private fun server(valid: String, calls: MutableList<String>): suspend (String) -> String = { token ->
        calls += token
        if (token != valid) throw ApiException(401, "A valid access token is required")
        "ok"
    }

    @Test fun `extracts standard responses output text`() {
        val response = JSONObject().put(
            "output",
            JSONArray().put(
                JSONObject().put(
                    "content",
                    JSONArray()
                        .put(JSONObject().put("type", "output_text").put("text", "EUR 10"))
                        .put(JSONObject().put("type", "refusal").put("text", "ignored"))
                        .put(JSONObject().put("type", "output_text").put("text", " remaining"))
                )
            )
        )

        assertEquals("EUR 10 remaining", responsesOutputText(response))
    }

    @Test fun `prefers convenience output text when present`() {
        assertEquals("ready", responsesOutputText(JSONObject().put("output_text", "ready")))
    }

    @Test fun `an expired token is renewed once and the call runs again`() = runBlocking {
        val calls = mutableListOf<String>()
        val renewed = mutableListOf<String>()
        val result = withRenewedTokenOn401({ "old" }, { rejected -> renewed += rejected; "new" }, server("new", calls))
        assertEquals("ok", result)
        assertEquals(listOf("old", "new"), calls)
        assertEquals(listOf("old"), renewed)
    }

    @Test fun `a valid token is not renewed`() = runBlocking {
        val calls = mutableListOf<String>()
        withRenewedTokenOn401({ "good" }, { error("must not renew") }, server("good", calls))
        assertEquals(listOf("good"), calls)
    }

    @Test fun `a second 401 is not retried again`() {
        val calls = mutableListOf<String>()
        val error = assertThrows(ApiException::class.java) {
            runBlocking { withRenewedTokenOn401({ "old" }, { "still-bad" }, server("never", calls)) }
        }
        assertEquals(401, error.statusCode)
        assertEquals(listOf("old", "still-bad"), calls)
    }

    @Test fun `other errors pass through without renewing`() {
        val error = assertThrows(ApiException::class.java) {
            runBlocking { withRenewedTokenOn401({ "t" }, { error("must not renew") }) { throw ApiException(503, "preparing") } }
        }
        assertEquals(503, error.statusCode)
    }
}
