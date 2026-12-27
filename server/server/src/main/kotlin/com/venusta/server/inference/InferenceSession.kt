package com.venusta.server.inference

import java.io.Closeable
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** One open chat of one user. The owner's settings are fixed for the chat when it opens. */
internal class InferenceSession(
    val id: String,
    val ownerUserId: UUID,
    val systemPrompt: String,
    val settings: EngineSettings,
    /** Whether replies must be JSON when no schema and no tools are set. */
    val responseFormat: Boolean,
    /** The shape every reply must have, enforced by the engine. */
    val responseSchema: JsonObject?,
    /** The app's tools; with them the engine's tool-call format is the reply shape. */
    val tools: JsonArray?,
    val parallelToolCalls: Boolean,
    val history: ChatHistory,
    var lastAccessMillis: Long
) {
    /** The id of the newest response, which `previous_response_id` names to continue this chat. */
    var latestResponseId: String? = null
    val generating = AtomicBoolean(false)
    private var stream: Closeable? = null

    fun attach(running: Closeable) = synchronized(this) { stream = running }
    fun detach() = synchronized(this) { stream = null }

    /** Stops a running answer. */
    fun stop() {
        synchronized(this) { stream?.close(); stream = null }
        generating.set(false)
    }
}
