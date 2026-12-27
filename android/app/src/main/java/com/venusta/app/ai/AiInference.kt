package com.venusta.app.ai

import android.net.Uri
import java.util.UUID

data class AiRuntimeSessionConfig(
    val clientName: String,
    /** The chat's instructions. */
    val systemPrompt: String,
    /** Null runs the model chosen in Nimbus AI or on the server dashboard (ADR 0013: engine settings stay there). */
    val modelId: String? = null,
    /** The JSON schema every reply must match; the engine decodes only replies of this shape. */
    val responseSchema: String? = null,
    /** The chat's tools as a JSON array of Responses function tools. The model answers with native tool calls or text. */
    val tools: String? = null,
    /** Background facts for the whole chat, sent as its first user message: the ledger overview. */
    val contextMessage: String? = null,
    /** A reply limit for this chat; null uses the engine's own. */
    val maxOutputTokens: Int? = null,
    /** The context size the app plans with until the engine reports its own. */
    val contextTokens: Int? = null,
    val sessionId: String = UUID.randomUUID().toString(),
    /** The chat kept by the app, so a new engine chat starts with the whole conversation. */
    val transcript: ChatTranscript? = null
)

data class AiInferenceUsage(
    val modelId: String,
    val modelName: String,
    val backend: String,
    val promptTokens: Int,
    val outputTokens: Int,
    val estimatedContextTokens: Int,
    val contextLimit: Int,
    val generationMilliseconds: Long,
    val cachedPromptTokens: Int = 0,
    val totalTokens: Int = promptTokens + outputTokens,
    val timeToFirstTokenMilliseconds: Long = 0,
    val queueMilliseconds: Long = 0,
    val networkMilliseconds: Long = 0,
    val tokensPerSecond: Double = if (generationMilliseconds > 0) outputTokens * 1_000.0 / generationMilliseconds else 0.0
)

/**
 * [cutOff] is true when the reply stopped at a length limit, so [text] is not complete. When [text] is a tool call,
 * [moreToolCalls] holds the other calls of the same reply, in the same form: "8 on coffee and 23.50 on groceries"
 * can come as two calls at once.
 */
data class AiInferenceResponse(val text: String, val usage: AiInferenceUsage, val cutOff: Boolean = false, val moreToolCalls: List<String> = emptyList())

interface AiInferenceSession {
    val sessionId: String
    /** The engine's context size for this chat in tokens, or 0 while it is not known. */
    val contextLimit: Int get() = 0
    suspend fun sendUserMessageDetailed(prompt: String, attachmentUri: Uri? = null, onDelta: (String) -> Unit = {}): AiInferenceResponse
    suspend fun sendToolResultDetailed(toolCallId: String, resultJson: String, onDelta: (String) -> Unit = {}): AiInferenceResponse
    /** Answers every call of one reply, as pairs of call id and result. */
    suspend fun sendToolResultsDetailed(results: List<Pair<String, String>>, onDelta: (String) -> Unit = {}): AiInferenceResponse =
        results.single().let { (id, result) -> sendToolResultDetailed(id, result, onDelta) }
    /** Keeps the results in the chat without asking for a reply, for a turn that they end. The next message follows them. */
    fun keepToolResults(results: List<Pair<String, String>>)
    suspend fun close()

}
