package com.venusta.app.ai

import android.content.Context
import com.venusta.app.BuildConfig
import com.venusta.app.assistant.AssistantDirectiveParser
import com.venusta.app.sync.ApiException
import com.venusta.app.sync.SessionStore
import com.venusta.app.sync.SyncManager
import com.venusta.app.sync.normalizeServerBaseUrl
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

data class RemoteInferenceStatus(
    val ready: Boolean,
    val inputTokens: Long,
    val cachedInputTokens: Long,
    val outputTokens: Long,
    val totalTokens: Long,
    val contextTokens: Int,
    val contextLimit: Int,
    /** The last try to load the model failed. The server has started a new one. */
    val loadFailed: Boolean = false
)

class RemoteResponsesClient(context: Context) {
    private val appContext = context.applicationContext
    private val sessions = SessionStore(appContext)
    @Volatile private var cachedStatus: RemoteInferenceStatus? = null
    @Volatile private var cachedStatusAtMillis: Long = 0

    fun isConfigured(): Boolean = sessions.serverUrl.isNotBlank() && sessions.load() != null

    suspend fun status(quick: Boolean = false): RemoteInferenceStatus {
        cachedStatus?.takeIf { System.currentTimeMillis() - cachedStatusAtMillis < 5_000L }?.let { return it }
        val credentials = credentials()
        val response = JSONObject(
            request(
                "GET",
                "/v1/inference/status",
                credentials,
                null,
                if (quick) 900 else 2_500,
                if (quick) 1_200 else 4_000
            )
        )
        return RemoteInferenceStatus(
            ready = response.optBoolean("ready"),
            inputTokens = response.optLong("inputTokens"),
            cachedInputTokens = response.optLong("cachedInputTokens"),
            outputTokens = response.optLong("outputTokens"),
            totalTokens = response.optLong("totalTokens"),
            contextTokens = response.optInt("contextTokens"),
            contextLimit = response.optInt("contextLimit"),
            loadFailed = response.optBoolean("loadFailed")
        ).also {
            // Cache only a ready answer, so waiting for the model sees it come up.
            if (it.ready) {
                cachedStatus = it
                cachedStatusAtMillis = System.currentTimeMillis()
            }
        }
    }

    fun openSession(config: AiRuntimeSessionConfig): AiInferenceSession = openRemoteResponsesSession(credentials(), config)

    private fun credentials(): RemoteCredentials = remoteCredentials(appContext, sessions)

    private suspend fun request(
        method: String,
        path: String,
        credentials: RemoteCredentials,
        body: String?,
        connectTimeout: Int,
        readTimeout: Int
    ): String = credentials.call { token -> remoteJsonRequest(method, path, credentials.baseUrl, token, body, connectTimeout, readTimeout) }
}

/** The signed-in server's address and token. Sync, chat and speech share one refresh, because the server replaces the refresh token on each use. */
internal fun remoteCredentials(appContext: Context, sessions: SessionStore = SessionStore(appContext)): RemoteCredentials {
    val session = sessions.load() ?: error("Sign in to your private Venusta server before using server inference")
    val baseUrl = normalizeServerBaseUrl(sessions.serverUrl, BuildConfig.DEBUG)
    return RemoteCredentials(baseUrl, session.accessToken) { rejected -> SyncManager.get(appContext).refreshAccessToken(rejected) }
}

/**
 * A chat on the private server. The phone calls it through [RemoteResponsesClient]; the assistant eval calls it
 * directly, so the eval runs the client that ships. The server opens the chat with the first request.
 */
internal fun openRemoteResponsesSession(credentials: RemoteCredentials, config: AiRuntimeSessionConfig): AiInferenceSession =
    ResponsesSession(ResponsesEndpoint(credentials, label = "Private server", modelName = "Private server model"), config)

/** One JSON request to the private server with a bearer token; an error status is thrown as [ApiException]. */
internal suspend fun remoteJsonRequest(
    method: String,
    path: String,
    baseUrl: String,
    token: String,
    body: String?,
    connectTimeout: Int,
    readTimeout: Int
): String = withContext(Dispatchers.IO) {
    val bytes = body?.encodeToByteArray()
    val connection = (URL(baseUrl + path).openConnection() as HttpURLConnection).apply {
        requestMethod = method
        instanceFollowRedirects = false
        this.connectTimeout = connectTimeout
        this.readTimeout = readTimeout
        setRequestProperty("Accept", "application/json")
        setRequestProperty("Authorization", "Bearer $token")
        if (bytes != null) {
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setFixedLengthStreamingMode(bytes.size)
            outputStream.use { it.write(bytes) }
        }
    }
    try {
        val status = connection.responseCode
        val raw = (if (status in 200..299) connection.inputStream else connection.errorStream)
            ?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (status !in 200..299) throw ApiException(status, remoteError(raw, status))
        raw
    } finally {
        connection.disconnect()
    }
}

/** The server address and access token. The token is renewed in place when the server says it expired. */
internal class RemoteCredentials(val baseUrl: String, @Volatile var accessToken: String, private val renew: suspend (String) -> String) {
    suspend fun <T> call(block: suspend (String) -> T): T =
        withRenewedTokenOn401({ accessToken }, { rejected -> renew(rejected).also { accessToken = it } }, block)
}

/**
 * Runs [call] with the current access token. Access tokens expire after a short time; when the server
 * answers 401, the token is renewed once and the call runs again. Any other error passes through.
 */
internal suspend fun <T> withRenewedTokenOn401(token: () -> String, renew: suspend (String) -> String, call: suspend (String) -> T): T {
    val first = token()
    return try {
        call(first)
    } catch (error: ApiException) {
        if (error.statusCode != 401) throw error
        call(renew(first))
    }
}

/**
 * The model's native tool call in a finished response, as the assistant's tool_call directive, so the turn runner
 * handles native and JSON replies the same way. Null when the reply is text.
 */
internal fun responsesFunctionCall(response: JSONObject): String? = responsesFunctionCalls(response).firstOrNull()

/** Every native tool call of a reply, in order. */
internal fun responsesFunctionCalls(response: JSONObject): List<String> {
    val output = response.optJSONArray("output") ?: return emptyList()
    return (0 until output.length()).mapNotNull { index ->
        val item = output.optJSONObject(index)?.takeIf { it.optString("type") == "function_call" } ?: return@mapNotNull null
        val arguments = runCatching { JSONObject(item.optString("arguments").ifBlank { "{}" }) }.getOrElse { JSONObject() }
        JSONObject().put("type", "tool_call").put("id", item.optString("call_id")).put("name", item.optString("name"))
            .put("arguments", arguments).toString()
    }
}

/** A code block or tags that a model puts around its request. */
private val directiveWrapper = Regex("(?s)(?:```\\w*|<tool_call>)\\s*(\\{.*\\})\\s*(?:```|</tool_call>)")

/** Text that only a request has, whole or cut off. */
private val directiveSign = Regex("\"type\"\\s*:\\s*\"(?:tool_call|final|clarification)\"|\\{\\s*\"tool_call\"|\"arguments\"\\s*:|<tool_call>")

/**
 * A native text reply as a directive: a reply that ends with a question asks the user; anything else answers.
 * A model can still write a directive as JSON text, for example when the user's own prompt asks for it. That text
 * is the directive, never words for the user.
 */
internal fun nativeTextDirective(text: String): String {
    val clean = text.replace(Regex("(?s)<think>.*?</think>"), "").trim()
    val bare = directiveWrapper.matchEntire(clean)?.groupValues?.get(1) ?: clean
    if (bare.startsWith("{") && runCatching { AssistantDirectiveParser.parse(bare) }.isSuccess) return bare
    // A request that cannot be read goes back as it is: the turn runner refuses it and asks the model to repair it.
    if (directiveSign.containsMatchIn(clean)) return clean
    val type = if (clean.endsWith("?")) "clarification" else "final"
    return JSONObject().put("type", type).put("message", clean).toString()
}

internal fun responsesOutputText(response: JSONObject): String {
    response.optString("output_text").takeIf { it.isNotBlank() }?.let { return it }
    val output = response.optJSONArray("output") ?: return ""
    val text = StringBuilder()
    for (index in 0 until output.length()) {
        val content = output.optJSONObject(index)?.optJSONArray("content") ?: continue
        for (contentIndex in 0 until content.length()) {
            val block = content.optJSONObject(contentIndex) ?: continue
            if (block.optString("type") == "output_text") text.append(block.optString("text"))
        }
    }
    return text.toString()
}

internal fun remoteError(raw: String, status: Int): String = runCatching {
    val objectValue = JSONObject(raw)
    objectValue.optString("message").ifBlank { objectValue.optJSONObject("error")?.optString("message").orEmpty() }
}.getOrNull()?.takeIf { !it.isNullOrBlank() } ?: when (status) {
    401 -> "Your private-server session expired. Sign in again."
    503 -> "The private model is unavailable or still loading."
    else -> "The private server returned $status"
}
