package com.venusta.app.eval

import android.net.Uri
import com.venusta.app.ai.AiInferenceResponse
import com.venusta.app.ai.AiInferenceSession
import com.venusta.app.ai.AiRuntimeSessionConfig
import com.venusta.app.ai.RemoteCredentials
import com.venusta.app.ai.openRemoteResponsesSession
import com.venusta.app.ai.remoteJsonRequest
import java.io.File
import org.json.JSONObject

/** A model session that counts what the eval reports for each scored turn. */
interface EvalSession : AiInferenceSession {
    val calls: Int
    val promptTokens: Int
    val outputTokens: Int
    val milliseconds: Long
    /** Starts counting again, so earlier turns do not count toward the next scored one. */
    fun resetCounters()
}

/**
 * A chat session on a real Venusta server, opened through the same client code as the phone
 * ([openRemoteResponsesSession]). The server runs its own active model and settings; the eval does not choose them.
 */
class ServerEvalSession private constructor(private val inner: AiInferenceSession) : EvalSession {
    override val sessionId: String get() = inner.sessionId
    override var calls = 0
        private set
    override var promptTokens = 0
        private set
    override var outputTokens = 0
        private set
    override var milliseconds = 0L
        private set

    override suspend fun sendUserMessageDetailed(prompt: String, attachmentUri: Uri?, onDelta: (String) -> Unit) =
        count { inner.sendUserMessageDetailed(prompt, attachmentUri, onDelta) }

    override suspend fun sendToolResultDetailed(toolCallId: String, resultJson: String, onDelta: (String) -> Unit) =
        count { inner.sendToolResultDetailed(toolCallId, resultJson, onDelta) }

    override suspend fun sendToolResultsDetailed(results: List<Pair<String, String>>, onDelta: (String) -> Unit) =
        count { inner.sendToolResultsDetailed(results, onDelta) }

    override fun keepToolResults(results: List<Pair<String, String>>) = inner.keepToolResults(results)
    override suspend fun close() = inner.close()


    override fun resetCounters() { calls = 0; promptTokens = 0; outputTokens = 0; milliseconds = 0 }

    private inline fun count(send: () -> AiInferenceResponse): AiInferenceResponse {
        ServerPace.waitForTurn()
        val started = System.nanoTime()
        return send().also {
            calls++
            promptTokens += it.usage.promptTokens
            outputTokens += it.usage.outputTokens
            milliseconds += (System.nanoTime() - started) / 1_000_000
        }
    }

    companion object {
        suspend fun open(login: ServerEvalLogin, config: AiRuntimeSessionConfig): ServerEvalSession {
            ServerPace.waitForTurn()
            return ServerEvalSession(openRemoteResponsesSession(login.credentials, config))
        }
    }
}

/**
 * The server allows 60 assistant requests a minute for each sign-in (INFERENCE_POLICY). A fast server
 * model answers quicker than that, so the eval keeps at least [GAP_MILLIS] between its requests.
 */
private object ServerPace {
    private const val GAP_MILLIS = 1_100L
    private var last = 0L

    @Synchronized
    fun waitForTurn() {
        val wait = last + GAP_MILLIS - System.currentTimeMillis()
        if (wait > 0) Thread.sleep(wait)
        last = System.currentTimeMillis()
    }
}

/**
 * The eval's sign-in to a Venusta server, from the file that bench/server_login.py writes:
 * {"server": "https://…", "refreshToken": "…"}. The server replaces the refresh token on each use,
 * so the new one is written back to the file.
 */
class ServerEvalLogin(private val file: File) {
    val server: String = JSONObject(file.readText()).getString("server").trimEnd('/')
    internal val credentials: RemoteCredentials by lazy { RemoteCredentials(server, refresh()) { refresh() } }

    @Synchronized
    private fun refresh(): String = kotlinx.coroutines.runBlocking {
        val saved = JSONObject(file.readText())
        val body = JSONObject().put("refreshToken", saved.getString("refreshToken")).toString()
        // The refresh route needs no access token; the empty bearer is ignored.
        val tokens = JSONObject(remoteJsonRequest("POST", "/v1/auth/refresh", server, "", body, 3_000, 10_000))
        file.writeText(saved.put("refreshToken", tokens.getString("refreshToken")).toString())
        tokens.getString("accessToken")
    }
}
