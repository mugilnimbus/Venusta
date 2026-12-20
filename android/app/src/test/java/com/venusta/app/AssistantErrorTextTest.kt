package com.venusta.app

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
        val text = assistantErrorText(SocketTimeoutException("timeout"), onServer = false)
        assertTrue(text.startsWith("Nimbus AI on this phone took too long"))
        assertTrue("server" !in text)
    }

    @Test
    fun anUnreachableNimbusAiSaysToOpenIt() {
        val text = assistantErrorText(IOException("request failed", ConnectException("Connection refused")), onServer = false)
        assertTrue(text.startsWith("Nimbus AI on this phone isn't answering."))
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
