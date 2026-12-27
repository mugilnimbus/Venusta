package com.venusta.app

import com.nimbus.ai.api.NimbusErrorCode
import com.nimbus.ai.sdk.NimbusError
import com.nimbus.ai.sdk.NimbusException
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantErrorTextTest {
    @Test
    fun anUnknownServerNameExplainsTailscaleAndTheSwitch() {
        val text = assistantErrorText(UnknownHostException("Unable to resolve host \"pc.example.ts.net\": No address associated with hostname"))
        assertTrue(text.startsWith("I can't find your server on the network."))
        assertTrue("Tailscale" in text && "This phone" in text)
    }

    @Test
    fun aWrappedNetworkFailureIsStillRecognised() {
        val text = assistantErrorText(IOException("request failed", ConnectException("Connection refused")))
        assertTrue(text.startsWith("Your server isn't answering."))
    }

    @Test
    fun aSlowServerSaysSo() {
        assertTrue(assistantErrorText(SocketTimeoutException("timeout")).startsWith("Your server took too long"))
    }

    @Test
    fun aSlowPhoneNamesNimbusAiNotTheServer() {
        val text = assistantErrorText(nimbus(NimbusErrorCode.TIMEOUT))
        assertTrue(text.startsWith("Nimbus AI on this phone took too long"))
        assertTrue("server" !in text)
    }

    @Test
    fun anUnreachableNimbusAiSaysToOpenIt() {
        val text = assistantErrorText(IOException("request failed", nimbus(NimbusErrorCode.CANNOT_START)))
        assertTrue(text.startsWith("Nimbus AI on this phone isn't answering."))
    }

    private fun nimbus(code: String, retryAfterMs: Long? = null) = NimbusException(NimbusError(code, "internal words", NimbusErrorCode.isRetryable(code), retryAfterMs))

    @Test
    fun everyNimbusErrorSaysWhatHappenedInPlainWords() {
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

    @Test
    fun aModelIdReadsAsItsName() {
        assertEquals("Gemma 4 E4B", readableModelName("gemma-4-e4b-it"))
        assertEquals("Gemma 4 E2B", readableModelName("gemma-4-e2b-it"))
        assertEquals("", readableModelName(""))
    }

    @Test
    fun otherFailuresKeepTheirOwnShortMessage() {
        assertEquals("the model refused", assistantErrorText(IllegalStateException("Tool loop: the model refused")))
        assertEquals("The assistant could not complete that request safely", assistantErrorText(IllegalStateException()))
    }
}
