package com.venusta.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.IBinder
import android.util.Base64
import com.venusta.app.sync.ApiException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException

/** Nimbus AI's local Responses endpoint on this phone (ADR 0013). */
internal const val NIMBUS_BASE_URL = "http://127.0.0.1:${BuildConfig.NIMBUS_PORT}"
private const val NIMBUS_WAKE_ACTION = "com.nimbus.ai.action.WAKE"
/** Connecting to a frozen app takes milliseconds; an older Nimbus AI without the wake service never connects. */
private const val NIMBUS_CONNECT_TIMEOUT_MS = 1_500L
private const val NIMBUS_ACCESS_ACTION = "com.nimbus.ai.action.REQUEST_ACCESS"
/** How long the status check waits before Nimbus AI counts as frozen. It answers in milliseconds when awake. */
private const val NIMBUS_CHECK_TIMEOUT_MS = 2_500
/** Nimbus AI that answered this recently is not checked again. */
private const val NIMBUS_AWAKE_NANOS = 2_000_000_000L
/** Invoice photos above this size are refused before they are sent. */
private const val MAX_IMAGE_BYTES = 12 * 1024 * 1024

/**
 * The token Nimbus AI gives this app for its endpoint. The user allows Venusta once in a Nimbus AI dialog; later
 * requests renew the token without a dialog and start the endpoint again if the user has it on.
 */
object NimbusAccess {
    /** Starts the Nimbus AI access screen and returns its result; MainActivity sets it while it exists. */
    @Volatile var launcher: (suspend (Intent) -> Intent?)? = null
    private val lock = Mutex()

    fun token(context: Context): String? = preferences(context).let { stored ->
        stored.getString("token", null)?.takeIf { stored.getLong("expires_at", 0) > System.currentTimeMillis() + 60_000 }
    }

    /** Asks Nimbus AI for a new token. [rejected] is the token the endpoint refused; another caller may have renewed it already. */
    suspend fun renew(context: Context, rejected: String?): String = lock.withLock {
        token(context)?.takeIf { it != rejected }?.let { return it }
        val launch = launcher ?: error("Open Venusta to connect to Nimbus AI")
        val request = Intent(NIMBUS_ACCESS_ACTION).setPackage(AI_RUNTIME_PACKAGE)
            .putExtra("scopes", arrayOf("CHAT", "VISION"))
            .putExtra("reason", "Venusta's assistant and invoice scanning run on this phone's model")
        val result = withContext(Dispatchers.Main.immediate) { launch(request) }
        val token = result?.getStringExtra("token")
            ?: error(result?.getStringExtra("error") ?: "Nimbus AI did not allow access")
        preferences(context).edit()
            .putString("token", token)
            .putLong("expires_at", result.getLongExtra("expiresAtMillis", System.currentTimeMillis() + 60 * 60_000))
            .apply()
        token
    }

    private fun preferences(context: Context) = context.applicationContext.getSharedPreferences("nimbus_access", Context.MODE_PRIVATE)
}

/**
 * Wakes a frozen Nimbus AI by connecting to its wake service, and runs [whileAwake] on that connection. Unlike the
 * access screen this does not bring Venusta back to the front, which makes some phones freeze Nimbus AI again at once.
 * Returns false when Nimbus AI did not connect or [whileAwake] failed.
 */
internal suspend fun wakeNimbus(context: Context, whileAwake: suspend () -> Unit): Boolean {
    val connected = CompletableDeferred<Unit>()
    val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) { connected.complete(Unit) }
        override fun onServiceDisconnected(name: ComponentName?) = Unit
    }
    val intent = Intent(NIMBUS_WAKE_ACTION).setPackage(AI_RUNTIME_PACKAGE)
    return try {
        if (!context.bindService(intent, connection, Context.BIND_AUTO_CREATE)) return false
        withTimeoutOrNull(NIMBUS_CONNECT_TIMEOUT_MS) { connected.await() } ?: return false
        whileAwake()
        true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    } finally {
        runCatching { context.unbindService(connection) }
    }
}

/** Nimbus AI on this phone: the same Responses client as the private server, at the local address. */
class AiRuntimeClient(private val context: Context) : InvoiceAiGateway {
    private val appContext = context.applicationContext

    override fun isInstalled(): Boolean = runCatching { appContext.packageManager.getApplicationInfo(AI_RUNTIME_PACKAGE, 0) }.isSuccess

    fun openRuntime(): Boolean = appContext.packageManager.getLaunchIntentForPackage(AI_RUNTIME_PACKAGE)?.let { intent ->
        appContext.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    } ?: false

    override suspend fun generate(systemPrompt: String, prompt: String, imageUri: Uri?, maxOutputTokens: Int, responseSchema: String?): String {
        val session = openSession(
            AiRuntimeSessionConfig(clientName = "Venusta invoice", systemPrompt = systemPrompt, maxOutputTokens = maxOutputTokens, responseSchema = responseSchema)
        )
        return try {
            session.sendUserMessage(prompt, imageUri)
        } finally {
            session.close()
        }
    }

    /**
     * Checks that the endpoint answers with a valid token, asking Nimbus AI for one first if needed, and reads
     * the context size Nimbus AI gives each chat, so the app can size what it sends.
     */
    suspend fun openSession(config: AiRuntimeSessionConfig): AiInferenceSession {
        require(isInstalled()) { "Install or open Nimbus AI to use on-device inference" }
        val credentials = RemoteCredentials(NIMBUS_BASE_URL, NimbusAccess.token(appContext).orEmpty()) { rejected ->
            NimbusAccess.renew(appContext, rejected)
        }
        if (credentials.accessToken.isEmpty()) credentials.accessToken = NimbusAccess.renew(appContext, null)
        val check: suspend () -> Int = {
            credentials.call { token -> remoteJsonRequest("GET", "/v1/nimbus/status", NIMBUS_BASE_URL, token, null, 1_500, NIMBUS_CHECK_TIMEOUT_MS) }
                .let { nimbusContextTokens(it) }
        }
        var contextTokens = 0
        var answered = false
        try {
            contextTokens = check()
            answered = true
        } catch (unreachable: IOException) {
            // Refused: the endpoint is not running (after an update or a restart), and a renewal starts it while the
            // user has it on. Timed out: Android froze Nimbus AI while it was idle. A network request does not wake a
            // frozen app, but connecting to its service or opening its access screen does.
            if (unreachable !is ConnectException && unreachable !is SocketTimeoutException) throw unreachable
            answered = unreachable is SocketTimeoutException && wakeNimbus(appContext) { contextTokens = check() }
            if (!answered) credentials.accessToken = NimbusAccess.renew(appContext, credentials.accessToken)
            if (!answered) runCatching { check() }
                .onSuccess { contextTokens = it; answered = true }
                .onFailure {
                    if (it is ConnectException) error("Turn on the local endpoint in Nimbus AI")
                    // Awake but still slow; the request itself waits much longer.
                    if (it !is SocketTimeoutException) throw it
                }
        } catch (error: ApiException) {
            if (error.statusCode == 403) error("Allow Venusta again in Nimbus AI: it needs chat and vision access")
            throw error
        }
        // A check that has just answered needs no second one before the first request.
        var answeredAt = if (answered) System.nanoTime() else System.nanoTime() - NIMBUS_AWAKE_NANOS
        return ResponsesSession(
            ResponsesEndpoint(
                credentials, label = "Nimbus AI", modelName = null, imageDataUrl = ::imageDataUrl,
                // The access screen also starts the endpoint while the user has it on, so it follows when the service did not help.
                wake = { if (!wakeNimbus(appContext) { check() }) credentials.accessToken = NimbusAccess.renew(appContext, credentials.accessToken) },
                probe = {
                    if (System.nanoTime() - answeredAt >= NIMBUS_AWAKE_NANOS) check()
                    answeredAt = System.nanoTime()
                }
            ),
            if (contextTokens > 0) config.copy(contextTokens = contextTokens, carriedCharacters = carriedChatLimit(config, contextTokens)) else config
        )
    }

    private suspend fun imageDataUrl(uri: Uri): String = withContext(Dispatchers.IO) {
        val type = appContext.contentResolver.getType(uri)?.takeIf { it.startsWith("image/") } ?: "image/jpeg"
        val bytes = appContext.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("The photo could not be read")
        require(bytes.size <= MAX_IMAGE_BYTES) { "The photo is too large to read on this phone" }
        "data:$type;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
    }
}

suspend fun AiInferenceSession.sendUserMessage(prompt: String, attachmentUri: Uri? = null, onDelta: (String) -> Unit = {}): String =
    sendUserMessageDetailed(prompt, attachmentUri, onDelta).text

/**
 * How much of an earlier chat fits when it moves to this phone, whose context is smaller than the server's. The
 * instructions, the tools, the overview and the reply come first; the chat gets half of the rest, and this turn's
 * look-ups the other half. Records are mostly numbers, so a token is counted as fewer characters than in plain text.
 */
internal fun carriedChatLimit(config: AiRuntimeSessionConfig, contextTokens: Int): Int {
    val fixedCharacters = config.systemPrompt.length + (config.tools?.length ?: 0) + (config.contextMessage?.length ?: 0)
    val freeTokens = contextTokens - (config.maxOutputTokens ?: 0) - fixedCharacters / 3
    return (freeTokens / 2 * 5 / 2).coerceAtLeast(0)
}

/** The context size in Nimbus AI's status, or 0 when an older Nimbus AI does not report it. */
internal fun nimbusContextTokens(statusJson: String): Int =
    runCatching { org.json.JSONObject(statusJson).optInt("contextTokens") }.getOrDefault(0).coerceAtLeast(0)
