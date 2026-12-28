package com.venusta.server.inference

import kotlinx.serialization.Serializable

/**
 * Opens a chat. Older apps also send model and sampling values; the owner's settings decide those, so they are ignored.
 * [tools] and [responseSchema] are JSON texts, and [contextMessage] holds background facts that are never trimmed.
 */
@Serializable
internal data class InferenceSessionOpenRequest(
    val sessionId: String,
    val systemPrompt: String,
    val responseFormat: Boolean = true,
    val responseSchema: String? = null,
    val tools: String? = null,
    /** Whether one reply may hold several tool calls. The app must then return all their results together. */
    val parallelToolCalls: Boolean = false,
    val contextMessage: String? = null
)

@Serializable
internal data class InferenceSessionOpenResponse(
    val sessionId: String,
    val state: String,
    val contextLimit: Int
)

@Serializable
internal data class InferenceStatusResponse(
    val ready: Boolean,
    /** The last try to load the model failed. Asking for the status starts a new one. */
    val loadFailed: Boolean,
    val inputTokens: Long,
    val cachedInputTokens: Long,
    val outputTokens: Long,
    val totalTokens: Long,
    val contextTokens: Int,
    val contextLimit: Int
)
