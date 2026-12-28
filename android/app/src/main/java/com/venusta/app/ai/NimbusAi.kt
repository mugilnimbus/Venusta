package com.venusta.app.ai

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import com.nimbus.ai.api.NimbusErrorCode
import com.nimbus.ai.sdk.AccessRequest
import com.nimbus.ai.sdk.Attachment
import com.nimbus.ai.sdk.FinishReason
import com.nimbus.ai.sdk.NimbusClient
import com.nimbus.ai.sdk.NimbusError
import com.nimbus.ai.sdk.NimbusEvent
import com.nimbus.ai.sdk.NimbusException
import com.nimbus.ai.sdk.NimbusRequest
import com.nimbus.ai.sdk.NimbusStatus
import com.nimbus.ai.sdk.NimbusTarget
import com.nimbus.ai.sdk.Permission
import com.nimbus.ai.sdk.Tool
import com.nimbus.ai.sdk.Turn
import com.venusta.app.BuildConfig
import com.venusta.app.assistant.AssistantDirectiveParser
import com.venusta.app.assistant.AssistantModelDirective
import com.venusta.app.assistant.ledgerOverviewMessage
import com.venusta.app.invoice.InvoiceAiGateway
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

const val AI_RUNTIME_PACKAGE = BuildConfig.NIMBUS_PACKAGE

/** The released Nimbus AI, or Nimbus AI Dev in a dev build made for it. */
internal val nimbusTarget: NimbusTarget =
    if (BuildConfig.NIMBUS_DEV_KEY.isEmpty()) NimbusTarget.Release else NimbusTarget.dev(BuildConfig.NIMBUS_DEV_KEY)

/** Invoice photos above this size are refused before they are sent. */
private const val MAX_IMAGE_BYTES = 12 * 1024 * 1024
/** Nimbus AI's own limits for a reply. */
private const val DEFAULT_REPLY_TOKENS = 1_024
private const val MIN_REPLY_TOKENS = 32

/** The Allow screen of Nimbus AI. The user allows Venusta once; Nimbus AI remembers it. */
object NimbusAccess {
    /** Opens the Allow screen and returns when it closes; MainActivity sets it while it exists. */
    @Volatile var launcher: (suspend (AccessRequest) -> Unit)? = null
    @Volatile private var askedAt = 0L

    /** [again] is false for the parts of one invoice scan, so a refusal is not followed by the same question at once. */
    internal suspend fun ask(again: Boolean) {
        if (!again && askedAt > 0 && SystemClock.elapsedRealtime() - askedAt < 60_000) return
        val launch = launcher ?: error("Open Venusta to connect to Nimbus AI")
        val request = AccessRequest(setOf(Permission.CHAT, Permission.IMAGES), "Venusta's assistant and invoice scanning run on this phone's model")
        withContext(Dispatchers.Main.immediate) { launch(request) }
        askedAt = SystemClock.elapsedRealtime()
    }
}

/** Nimbus AI on this phone (ADR 0016). */
class AiRuntimeClient(context: Context) : InvoiceAiGateway {
    private val appContext = context.applicationContext

    override fun isInstalled(): Boolean = Build.VERSION.SDK_INT >= 27 &&
        runCatching { appContext.packageManager.getApplicationInfo(AI_RUNTIME_PACKAGE, 0) }.isSuccess

    fun openRuntime(): Boolean = appContext.packageManager.getLaunchIntentForPackage(AI_RUNTIME_PACKAGE)?.let { intent ->
        appContext.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    } ?: false

    override suspend fun generate(systemPrompt: String, prompt: String, imageUri: Uri?, maxOutputTokens: Int, responseSchema: String?): String {
        val session = open(
            AiRuntimeSessionConfig(clientName = "Venusta invoice", systemPrompt = systemPrompt, maxOutputTokens = maxOutputTokens, responseSchema = responseSchema),
            if (imageUri == null) setOf(Permission.CHAT) else setOf(Permission.CHAT, Permission.IMAGES), askAgain = false
        )
        return try {
            val reply = session.sendUserMessageDetailed(prompt, imageUri)
            // Half a receipt or half a JSON object would lose items without a word, so the scan uses its own reading instead.
            check(!reply.cutOff) { "the reply was longer than the model's limit" }
            reply.text
        } finally {
            session.close()
        }
    }

    suspend fun openSession(config: AiRuntimeSessionConfig): AiInferenceSession = open(config, setOf(Permission.CHAT), askAgain = true)

    /** Connects, asks the user for access if it is missing, and reads the size of the model's context. */
    private suspend fun open(config: AiRuntimeSessionConfig, needed: Set<Permission>, askAgain: Boolean): AiInferenceSession {
        require(isInstalled()) { "Install or open Nimbus AI to use on-device inference" }
        // The token of Nimbus AI 1.x. Nothing uses it any more.
        appContext.deleteSharedPreferences("nimbus_access")
        val client = NimbusClient(appContext, nimbusTarget)
        try {
            var status = try {
                client.status()
            } catch (refused: NimbusException) {
                if (refused.error.code != NimbusErrorCode.ACCESS_REQUIRED) throw refused
                null
            }
            if (status == null || !status.granted.containsAll(needed)) {
                NimbusAccess.ask(askAgain)
                status = client.status()
            }
            if (!status.granted.containsAll(needed)) throw NimbusException(NimbusError(NimbusErrorCode.PERMISSION_MISSING, "", retryable = false))
            if (!status.ready) throw NimbusException(NimbusError(NimbusErrorCode.NO_MODEL, "", retryable = false))
            return NimbusSession(client, config, status, ::imageBytes)
        } catch (failure: Throwable) {
            client.close()
            throw failure
        }
    }

    private suspend fun imageBytes(uri: Uri): ByteArray = withContext(Dispatchers.IO) {
        val bytes = appContext.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("The photo could not be read")
        require(bytes.size <= MAX_IMAGE_BYTES) { "The photo is too large to read on this phone" }
        bytes
    }
}

/** The part of the context that may be in use before old look-up results are removed. */
private const val CLEAN_UP_AT = 0.5

/**
 * One chat with the model in Nimbus AI, which keeps no chat of its own: every request carries the whole conversation.
 * With the same conversation key Nimbus AI reads only the new part, as long as the earlier part is unchanged. So the
 * chat never changes inside a turn. When it is half full, the results of finished look-ups leave it before the next
 * question, and when it still does not fit, its older half goes at once. The ledger overview goes with the instructions,
 * the only part that Nimbus AI never leaves out when it shortens a chat itself.
 */
internal class NimbusSession(
    private val client: NimbusClient,
    private val config: AiRuntimeSessionConfig,
    private val status: NimbusStatus,
    private val readImage: suspend (Uri) -> ByteArray
) : AiInferenceSession {
    override val sessionId: String = config.sessionId
    @Volatile override var contextLimit: Int = status.contextTokens
        private set
    /** The whole chat, for the next engine. */
    private val transcript = config.transcript ?: ChatTranscript()
    /** The chat as this model gets it. */
    private val chat = transcript.copy(carriedChatLimit(config, status.contextTokens))
    private val nativeTools = config.tools != null
    private val tools = config.tools?.let(::nimbusTools).orEmpty()
    private val replyTokens = (config.maxOutputTokens ?: DEFAULT_REPLY_TOKENS).coerceAtLeast(MIN_REPLY_TOKENS)
    /** The background facts in the instructions, and newer ones that so far only a message of the chat holds. */
    private var background = config.contextMessage?.takeIf { it.isNotBlank() }
    private var newestOverview: String? = null
    /** The exact size of the chat after the last answer, or 0 when it is not known. */
    private var usedTokens = 0
    /** Whether the last reply asked for a tool as JSON text. The engine made no call then, so it has none to match a result to. */
    private var toolCallWasText = false

    override suspend fun sendUserMessageDetailed(prompt: String, attachmentUri: Uri?, onDelta: (String) -> Unit): AiInferenceResponse {
        if (nativeTools && !ChatTranscript.isProtocolText(prompt)) forgetFinishedLookups()
        val images = listOfNotNull(attachmentUri?.let { Attachment.image(readImage(it)) })
        val reply = send(JSONArray().put(userMessage(prompt)), images, afterTool = false, onDelta)
        runCatching { JSONObject(prompt).optString("ledger_update") }.getOrNull()?.takeIf { it.isNotBlank() }?.let { newestOverview = it }
        return reply
    }

    override suspend fun sendToolResultDetailed(toolCallId: String, resultJson: String, onDelta: (String) -> Unit): AiInferenceResponse =
        sendToolResultsDetailed(listOf(toolCallId to resultJson), onDelta)

    override suspend fun sendToolResultsDetailed(results: List<Pair<String, String>>, onDelta: (String) -> Unit): AiInferenceResponse {
        check(nativeTools) { "Tool results need a chat opened with tools" }
        return send(toolResultItems(results, toolCallWasText), emptyList(), afterTool = true, onDelta)
    }

    override fun keepToolResults(results: List<Pair<String, String>>) {
        val input = toolResultItems(results, toolCallWasText)
        transcript.record(input, null, "")
        chat.record(input, null, "")
        // The engine has not counted these yet, so the check for room must.
        if (usedTokens > 0) usedTokens += input.toString().length / 3
    }

    private suspend fun send(input: JSONArray, images: List<Attachment>, afterTool: Boolean, onDelta: (String) -> Unit): AiInferenceResponse {
        // An almost full context is accepted, but the answer then stops after a few words, so make room first.
        val room = contextLimit - replyTokens - usedTokens
        if (usedTokens > 0) {
            if (input.toString().length / 3 > room) shorten(afterTool)
            // A token has one byte or more. So Nimbus AI may find this too long and leave out old messages itself.
            else if (input.toString().toByteArray().size > room) useNewestOverview()
        }
        while (true) {
            try {
                return respond(input, images, afterTool, onDelta)
            } catch (full: NimbusException) {
                // Nimbus AI counts before it answers, so nothing was shown yet.
                if (full.error.code != NimbusErrorCode.CONTEXT_EXCEEDED || !shorten(afterTool)) throw full
            }
        }
    }

    /** Before a new question. Nimbus AI then reads the whole chat again, so this waits until the chat has grown. */
    private fun forgetFinishedLookups() {
        if (usedTokens <= contextLimit * CLEAN_UP_AT) return
        val saved = chat.forgetFinishedLookups()
        if (saved == 0) return
        useNewestOverview()
        // Counted low, so the check for room stays on the safe side.
        usedTokens = (usedTokens - saved / 5).coerceAtLeast(0)
    }

    /**
     * The message that brought the newest overview may leave the chat, and the model must not fall back to an older one.
     * Nimbus AI then reads the whole chat again, so this waits until a message may leave.
     */
    private fun useNewestOverview() {
        newestOverview?.let { background = ledgerOverviewMessage(it) }
        newestOverview = null
    }

    private fun shorten(afterTool: Boolean): Boolean {
        useNewestOverview()
        usedTokens = 0
        return chat.shorten(keepNewest = afterTool)
    }

    private suspend fun respond(input: JSONArray, images: List<Attachment>, afterTool: Boolean, onDelta: (String) -> Unit): AiInferenceResponse {
        val turns = chat.with(input).map(::turn)
        val request = NimbusRequest(
            conversation = if (images.isEmpty()) turns else turns.dropLast(1) + (turns.last() as Turn.User).copy(attachments = images),
            instructions = listOfNotNull(config.systemPrompt, background).joinToString("\n\n"), tools = tools, responseSchema = config.responseSchema, maxOutputTokens = replyTokens,
            // The likeliest word each time: amounts and tool calls must not vary.
            temperature = 0.0, topP = 1.0, topK = 1,
            conversationKey = sessionId.takeIf { nativeTools }
        )
        val sentAt = System.nanoTime()
        var startedAt = sentAt
        var firstTextAt = 0L
        val text = StringBuilder()
        val calls = mutableListOf<NimbusEvent.ToolCall>()
        var ending: NimbusEvent? = null
        client.respond(request).collect { event ->
            when (event) {
                NimbusEvent.Started -> startedAt = System.nanoTime()
                is NimbusEvent.TextDelta -> {
                    if (firstTextAt == 0L) firstTextAt = System.nanoTime()
                    text.append(event.text)
                    onDelta(event.text)
                }
                is NimbusEvent.ToolCall -> calls += event
                is NimbusEvent.Completed, is NimbusEvent.Failed, NimbusEvent.Cancelled -> ending = event
                else -> Unit
            }
        }
        val end = when (val last = ending) {
            is NimbusEvent.Completed -> last
            is NimbusEvent.Failed -> throw NimbusException(last.error)
            else -> error("Nimbus AI stopped this answer. Send the message again.")
        }
        val output = JSONArray()
        if (text.isNotBlank()) output.put(JSONObject().put("type", "message").put("content",
            JSONArray().put(JSONObject().put("type", "output_text").put("text", text.toString()))))
        calls.forEach { output.put(JSONObject().put("type", "function_call").put("call_id", it.callId).put("name", it.name).put("arguments", it.arguments)) }
        val response = JSONObject().put("output", output)
        val cutOff = end.finishReason == FinishReason.LENGTH
        val directive = responseDirective(response, text.toString(), nativeTools, afterTool, cutOff)
        transcript.record(input, output, "")
        chat.record(input, output, "")
        toolCallWasText = nativeTools && calls.isEmpty() &&
            runCatching { AssistantDirectiveParser.parse(directive) }.getOrNull() is AssistantModelDirective.ToolCall
        val usage = end.usage
        usage.contextTokens?.let { contextLimit = it }
        usedTokens = usage.contextUsedTokens ?: 0
        return AiInferenceResponse(
            text = directive,
            usage = AiInferenceUsage(
                modelId = end.modelId,
                // Nimbus AI adds what the model can read: "Gemma 4 E4B · Vision + audio".
                modelName = status.modelName?.takeIf { status.modelId == end.modelId }?.substringBefore(" · ") ?: readableModelName(end.modelId),
                backend = "Nimbus AI · ${end.backend}",
                promptTokens = usage.inputTokens ?: 0,
                cachedPromptTokens = usage.cachedInputTokens ?: 0,
                outputTokens = usage.outputTokens ?: 0,
                estimatedContextTokens = usedTokens,
                contextLimit = contextLimit,
                generationMilliseconds = (System.nanoTime() - startedAt) / 1_000_000,
                timeToFirstTokenMilliseconds = if (firstTextAt > 0) (firstTextAt - sentAt) / 1_000_000 else 0,
                queueMilliseconds = (startedAt - sentAt) / 1_000_000
            ),
            cutOff = cutOff,
            moreToolCalls = if (nativeTools) responsesFunctionCalls(response).drop(1) else emptyList()
        )
    }

    override suspend fun close() = client.close()
}

private fun turn(item: JSONObject): Turn = when (item.optString("type", "message")) {
    "function_call" -> Turn.ToolCall(item.getString("call_id"), item.getString("name"), item.getString("arguments"))
    "function_call_output" -> Turn.ToolResult(item.getString("call_id"), item.getString("output"))
    else -> item.getJSONArray("content").getJSONObject(0).getString("text")
        .let { if (item.getString("role") == "assistant") Turn.Assistant(it) else Turn.User(it) }
}

private fun nimbusTools(responsesTools: String): List<Tool> = JSONArray(responsesTools).let { list ->
    (0 until list.length()).map(list::getJSONObject).map { Tool(it.getString("name"), it.getString("description"), it.getJSONObject("parameters").toString()) }
}

/** What the user reads when Nimbus AI cannot answer: the cause and what to do. */
internal fun nimbusErrorText(error: NimbusError): String = when (error.code) {
    NimbusErrorCode.NOT_INSTALLED -> "Nimbus AI is not installed on this phone."
    NimbusErrorCode.UNTRUSTED_SERVER -> "The installed Nimbus AI is not the genuine app. Install it again from its release page."
    NimbusErrorCode.API_NOT_SUPPORTED -> "This Nimbus AI is too old for Venusta. Update Nimbus AI to its newest version."
    NimbusErrorCode.CANNOT_START, NimbusErrorCode.SERVER_STOPPED -> "Nimbus AI on this phone isn't answering. Open Nimbus AI once, then try again."
    NimbusErrorCode.ACCESS_REQUIRED -> "Venusta is not allowed in Nimbus AI. Send the message again, then tap Allow."
    NimbusErrorCode.PERMISSION_MISSING -> "Venusta may not send pictures to Nimbus AI. Allow it there under Apps."
    NimbusErrorCode.NO_MODEL -> "Nimbus AI has no model yet. Open Nimbus AI and download one."
    NimbusErrorCode.MODEL_LOAD_FAILED -> "The model in Nimbus AI cannot start on this phone. Open Nimbus AI and choose another model."
    NimbusErrorCode.NOT_ENOUGH_MEMORY -> "The phone has too little free memory for the model. Close other apps, then try again."
    NimbusErrorCode.TOO_HOT -> "The phone is too hot to run the model. Wait a minute, then try again."
    NimbusErrorCode.BUSY -> "Nimbus AI is busy." + (error.retryAfterMs?.let { " Try again in ${((it + 999) / 1000).coerceAtLeast(1)} seconds." } ?: " Try again shortly.")
    NimbusErrorCode.TIMEOUT -> "Nimbus AI on this phone took too long to answer. Try again."
    NimbusErrorCode.ENGINE_FAILED -> "The model stopped during the answer. Try again."
    NimbusErrorCode.CONTEXT_EXCEEDED -> "This message is too long for the model on this phone. Send a shorter one."
    NimbusErrorCode.UNSUPPORTED_INPUT -> "The model in Nimbus AI cannot read pictures. Choose another model there."
    else -> "Nimbus AI could not answer (${error.code}). " + if (error.retryable) "Try again." else error.message
}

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
