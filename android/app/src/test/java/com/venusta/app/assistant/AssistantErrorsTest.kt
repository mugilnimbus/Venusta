package com.venusta.app.assistant

import com.nimbus.ai.api.NimbusErrorCode
import com.nimbus.ai.sdk.NimbusError
import com.nimbus.ai.sdk.NimbusException
import com.venusta.app.ai.readableModelName
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantErrorsTest {
    @Test fun `an unknown server name explains tailscale and the switch`() {
        val text = assistantErrorText(UnknownHostException("Unable to resolve host \"pc.example.ts.net\": No address associated with hostname"))
        assertTrue(text.startsWith("I can't find your server on the network."))
        assertTrue("Tailscale" in text && "This phone" in text)
    }

    @Test fun `a wrapped network failure is still recognised`() {
        val text = assistantErrorText(IOException("request failed", ConnectException("Connection refused")))
        assertTrue(text.startsWith("Your server isn't answering."))
    }

    @Test fun `a slow server says so`() {
        assertTrue(assistantErrorText(SocketTimeoutException("timeout")).startsWith("Your server took too long"))
    }

    @Test fun `a slow phone names nimbus ai not the server`() {
        val text = assistantErrorText(nimbus(NimbusErrorCode.TIMEOUT))
        assertTrue(text.startsWith("Nimbus AI on this phone took too long"))
        assertTrue("server" !in text)
    }

    @Test fun `an unreachable nimbus ai says to open it`() {
        val text = assistantErrorText(IOException("request failed", nimbus(NimbusErrorCode.CANNOT_START)))
        assertTrue(text.startsWith("Nimbus AI on this phone isn't answering."))
    }

    private fun nimbus(code: String, retryAfterMs: Long? = null) = NimbusException(NimbusError(code, "internal words", NimbusErrorCode.isRetryable(code), retryAfterMs))

    @Test fun `every nimbus error says what happened in plain words`() {
        // These mean a fault in one of the two apps, so the code helps the person who reads the report.
        val faults = setOf(NimbusErrorCode.INVALID_REQUEST, NimbusErrorCode.UNSUPPORTED_OPTION, NimbusErrorCode.UNSUPPORTED_CLIENT, NimbusErrorCode.INPUT_TOO_LARGE, NimbusErrorCode.INTERNAL)
        (NimbusErrorCode.ALL - faults).forEach { code ->
            val text = assistantErrorText(nimbus(code))
            assertTrue("$code: $text", code !in text && "internal words" !in text)
        }
        assertTrue(assistantErrorText(nimbus(NimbusErrorCode.INTERNAL)).contains("INTERNAL"))
        assertEquals("Nimbus AI is busy. Try again in 2 seconds.", assistantErrorText(nimbus(NimbusErrorCode.BUSY, 1_500)))
        assertEquals("Nimbus AI could not answer (NEW_CODE). internal words", assistantErrorText(nimbus("NEW_CODE")))
    }

    @Test fun `a model id reads as its name`() {
        assertEquals("Gemma 4 E4B", readableModelName("gemma-4-e4b-it"))
        assertEquals("Gemma 4 E2B", readableModelName("gemma-4-e2b-it"))
        assertEquals("", readableModelName(""))
    }

    @Test fun `other failures keep their own short message`() {
        assertEquals("the model refused", assistantErrorText(IllegalStateException("Tool loop: the model refused")))
        assertEquals("The assistant could not complete that request safely", assistantErrorText(IllegalStateException()))
    }
}
