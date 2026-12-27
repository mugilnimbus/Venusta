package com.venusta.app.assistant

import com.nimbus.ai.sdk.NimbusException
import com.venusta.app.ai.nimbusErrorText

/**
 * What the chat says when a turn fails. Network failures get a plain cause and fix instead of
 * Android's own wording, such as "No address associated with hostname".
 */
internal fun assistantErrorText(failure: Throwable): String {
    val chain = generateSequence(failure) { it.cause }.take(8).toList()
    return when {
        chain.any { it is NimbusException } -> nimbusErrorText(chain.firstNotNullOf { it as? NimbusException }.error)
        chain.any { it is java.net.UnknownHostException } ->
            "I can't find your server on the network. If it runs on Tailscale, turn Tailscale on in this phone. Or tap **Your server** above and switch to **This phone**."
        chain.any { it is java.net.SocketTimeoutException } ->
            "Your server took too long to answer. Try again, or tap **Your server** above and switch to **This phone**."
        chain.any { it is java.net.ConnectException || it is java.net.NoRouteToHostException } ->
            "Your server isn't answering. Check that it is running on your computer, or tap **Your server** above and switch to **This phone**."
        chain.any { it is javax.net.ssl.SSLException } ->
            "The secure connection to your server failed. Check the server address in Settings → Sync & backup."
        else -> failure.message?.substringAfterLast(": ")?.take(300)?.ifBlank { null }
            ?: "The assistant could not complete that request safely"
    }
}
