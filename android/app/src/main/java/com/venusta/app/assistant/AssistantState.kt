package com.venusta.app.assistant

import com.venusta.app.ai.RemoteInferenceStatus
import com.venusta.app.data.StoredAssistantMessage
import java.util.UUID

enum class AssistantMessageRole { USER, ASSISTANT }

data class AssistantUiMessage(
    val id: String,
    val role: AssistantMessageRole,
    val text: String,
    /** The model's answer quotes only numbers that came from the ledger tools. App-written messages leave it false. */
    val authoritative: Boolean = false,
    /** The record this message saved; the chat shows it as a card that opens the record for editing. */
    val saved: SavedRecordRef? = null,
    /** What Undo puts back for the change this message reports, until the chat is cleared. */
    val undo: AssistantUndo? = null,
    /** The chart this message shows; [text] is then its title. */
    val chart: AssistantChart? = null
)

/** A message of the saved chat, or null for a role that this version does not show. */
internal fun StoredAssistantMessage.toUiMessage(): AssistantUiMessage? {
    val sender = AssistantMessageRole.entries.firstOrNull { it.name == role } ?: return null
    return AssistantUiMessage(id, sender, content, state == "AUTHORITATIVE", SavedRecordRef.decode(savedRecord), AssistantUndo.decode(undo), AssistantChart.decode(chart))
}

enum class SavedRecordKind { TRANSACTION, LOAN, TRANSFER, LOAN_PAYMENT, INVESTMENT_ENTRY }

data class SavedRecordRef(val kind: SavedRecordKind, val id: String) {
    /** Stored form, "KIND:id". */
    fun encode(): String = "${kind.name}:$id"

    companion object {
        fun decode(value: String?): SavedRecordRef? {
            val kind = value?.substringBefore(':', "")?.let { name -> SavedRecordKind.entries.firstOrNull { it.name == name } } ?: return null
            return value.substringAfter(':').takeIf { it.isNotBlank() }?.let { SavedRecordRef(kind, it) }
        }
    }
}

data class AssistantUiState(
    val conversationId: String = "",
    val messages: List<AssistantUiMessage> = emptyList(),
    val partial: String = "",
    val busy: Boolean = false,
    val runtimeInstalled: Boolean = false,
    val remoteConfigured: Boolean = false,
    val remoteStatus: RemoteInferenceStatus? = null,
    val remoteStatusError: String? = null,
    /** Entries prepared by the assistant, one card each, waiting for the user's Save. */
    val entryDrafts: List<AssistantEntryDraft> = emptyList(),
    /** A plain progress line, such as the invoice scan stage. Model output never goes here. */
    val progressLabel: String = "",
    val error: String? = null,
    val settings: FinanceAssistantSettings = FinanceAssistantSettings(),
    val telemetry: AssistantSessionTelemetry = AssistantSessionTelemetry(),
    val lifetimeTelemetry: AssistantLifetimeTelemetry = AssistantLifetimeTelemetry(),
    /** Saves, undos and corrections over the kept turn traces (AI-11). */
    val traceSummary: AssistantTraceSummary = AssistantTraceSummary(0, 0, 0, 0, 0)
) {
    val inferenceAvailable: Boolean get() = runtimeInstalled || remoteConfigured
}

/** Where the assistant runs, for the chat header: "Your server" or "This phone · Gemma 4 E2B". */
fun AssistantUiState.engineLine(): String {
    val backend = telemetry.backend
    return when {
        // The server keeps its model name private, so the app does not guess one.
        backend.startsWith("Private server") -> "Your server"
        backend.isNotBlank() && backend != "Not connected" -> "This phone · " + telemetry.modelName
        !inferenceAvailable -> "Not set up"
        settings.inferenceLocation == FinanceAssistantInferenceLocation.ON_DEVICE -> "This phone"
        settings.inferenceLocation == FinanceAssistantInferenceLocation.PRIVATE_SERVER -> "Your server"
        remoteConfigured -> "Your server, or this phone when it is offline"
        else -> "This phone"
    }
}

data class AssistantTraceEvent(
    val id: String = UUID.randomUUID().toString(),
    val label: String,
    val detail: String
)

data class AssistantSessionTelemetry(
    val modelId: String = "gemma-4-e2b-it",
    val modelName: String = "Gemma 4 E2B",
    val backend: String = "Not connected",
    val requestCount: Int = 0,
    val toolCallCount: Int = 0,
    val promptTokensProcessed: Int = 0,
    val cachedPromptTokens: Int = 0,
    val outputTokensGenerated: Int = 0,
    val totalTokensUsed: Int = 0,
    val estimatedContextTokens: Int = 0,
    val contextLimit: Int = 4_096,
    val lastGenerationMilliseconds: Long = 0,
    val totalGenerationMilliseconds: Long = 0,
    val lastTimeToFirstTokenMilliseconds: Long = 0,
    val lastQueueMilliseconds: Long = 0,
    val lastNetworkMilliseconds: Long = 0,
    val lastTokensPerSecond: Double = 0.0,
    val localRequestCount: Int = 0,
    val remoteRequestCount: Int = 0,
    val trace: List<AssistantTraceEvent> = emptyList()
)
