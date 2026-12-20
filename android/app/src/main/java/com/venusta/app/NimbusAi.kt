package com.venusta.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import com.venusta.app.sync.ApiException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.net.ConnectException

/** Nimbus AI's local Responses endpoint on this phone (ADR 0013). */
internal const val NIMBUS_BASE_URL = "http://127.0.0.1:8765"
private const val NIMBUS_ACCESS_ACTION = "com.nimbus.ai.action.REQUEST_ACCESS"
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

/** Nimbus AI on this phone: the same Responses client as the private server, at the local address. */
class AiRuntimeClient(private val context: Context) : InvoiceAiGateway {
    private val appContext = context.applicationContext

    override fun isInstalled(): Boolean = runCatching { appContext.packageManager.getApplicationInfo(AI_RUNTIME_PACKAGE, 0) }.isSuccess

    fun openRuntime(): Boolean = appContext.packageManager.getLaunchIntentForPackage(AI_RUNTIME_PACKAGE)?.let { intent ->
        appContext.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    } ?: false

    override suspend fun generate(systemPrompt: String, prompt: String, imageUri: Uri?, maxOutputTokens: Int): String {
        val session = openSession(
            AiRuntimeSessionConfig(clientName = "Venusta invoice", systemPrompt = systemPrompt, maxOutputTokens = maxOutputTokens)
        )
        return try {
            session.sendUserMessage(prompt, imageUri)
        } finally {
            session.close()
        }
    }

    /** Checks that the endpoint answers with a valid token, asking Nimbus AI for one first if needed. */
    suspend fun openSession(config: AiRuntimeSessionConfig): AiInferenceSession {
        require(isInstalled()) { "Install or open Nimbus AI to use on-device inference" }
        val credentials = RemoteCredentials(NIMBUS_BASE_URL, NimbusAccess.token(appContext).orEmpty()) { rejected ->
            NimbusAccess.renew(appContext, rejected)
        }
        if (credentials.accessToken.isEmpty()) credentials.accessToken = NimbusAccess.renew(appContext, null)
        val check: suspend () -> Unit = { credentials.call { token -> remoteJsonRequest("GET", "/v1/models", NIMBUS_BASE_URL, token, null, 1_500, 4_000) } }
        try {
            check()
        } catch (refused: ConnectException) {
            // The endpoint is not running (after an update or a restart); a renewal starts it while the user has it on.
            credentials.accessToken = NimbusAccess.renew(appContext, credentials.accessToken)
            runCatching { check() }.onFailure {
                if (it is ConnectException) error("Turn on the local endpoint in Nimbus AI") else throw it
            }
        } catch (error: ApiException) {
            if (error.statusCode == 403) error("Allow Venusta again in Nimbus AI: it needs chat and vision access")
            throw error
        }
        return ResponsesSession(
            ResponsesEndpoint(credentials, label = "Nimbus AI", modelName = null, imageDataUrl = ::imageDataUrl),
            config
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
