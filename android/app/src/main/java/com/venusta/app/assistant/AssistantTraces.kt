package com.venusta.app.assistant

import android.content.Context
import com.venusta.app.data.LocalCipher
import com.venusta.app.edits.saved
import org.json.JSONArray
import org.json.JSONObject

/** One tool call in a turn: what the model asked for and how much came back (AI-03, Issue #19). */
data class AssistantToolTrace(val name: String, val arguments: String, val resultCharacters: Int, val status: String)

/**
 * What one assistant turn did, kept only on this phone and cleared with the chat (AI-03, Issue #19).
 * It never holds a password, token or server address. The counts feed the correction rate (AI-11, Issue #20).
 */
data class AssistantTurnTrace(
    val id: String,
    val startedAtMillis: Long,
    val promptVersion: Int,
    val modelId: String = "",
    val backend: String = "",
    val contextTokens: Int = 0,
    val maxOutputTokens: Int = 0,
    val maxToolCalls: Int = 0,
    val tools: List<AssistantToolTrace> = emptyList(),
    val inputTokens: Long = 0,
    /** The largest context the model saw in this turn, and the limit it had (context engineering). */
    val peakContextTokens: Int = 0,
    val contextLimit: Int = 0,
    val outputTokens: Long = 0,
    val milliseconds: Long = 0,
    /** answer, clarification, entries or error. */
    val outcome: String = "",
    val cards: Int = 0,
    val saved: Int = 0,
    val undone: Int = 0,
    /** Saved records that the user edited or deleted soon after the save. */
    val corrected: Int = 0,
    val savedRecordIds: List<String> = emptyList(),
    val savedMessageIds: List<String> = emptyList(),
    val lastSavedAtMillis: Long = 0
)

/** Totals over the kept turns, shown in the assistant settings. */
data class AssistantTraceSummary(
    val turns: Int, val saved: Int, val undone: Int, val corrected: Int, val tokensPerTurn: Long,
    /** The fullest context of any kept turn, as a share of its limit; null when no turn reported it. */
    val fullestContext: Double? = null
) {
    /** Share of saved assistant changes that the user undid or corrected; null before the first save. */
    val correctionRate: Double? get() = if (saved == 0) null else (undone + corrected).toDouble() / saved
}

internal object AssistantTraces {
    const val KEPT_TURNS = 100
    /** An edit within this time after an assistant save counts as a correction. */
    const val CORRECTION_WINDOW_MILLIS = 10 * 60 * 1000L

    fun upsert(traces: List<AssistantTurnTrace>, trace: AssistantTurnTrace): List<AssistantTurnTrace> =
        (traces.filterNot { it.id == trace.id } + trace).sortedBy { it.startedAtMillis }.takeLast(KEPT_TURNS)

    fun saved(traces: List<AssistantTurnTrace>, turnId: String, recordId: String?, messageId: String, now: Long) = traces.map {
        if (it.id != turnId) it else it.copy(
            saved = it.saved + 1, savedRecordIds = it.savedRecordIds + listOfNotNull(recordId),
            savedMessageIds = it.savedMessageIds + messageId, lastSavedAtMillis = now
        )
    }

    fun undone(traces: List<AssistantTurnTrace>, messageId: String) = traces.map {
        if (messageId in it.savedMessageIds) it.copy(undone = it.undone + 1) else it
    }

    /** The user changed [recordId]. Counts once for each turn that saved it within the correction window. */
    fun edited(traces: List<AssistantTurnTrace>, recordId: String, now: Long) = traces.map {
        if (recordId in it.savedRecordIds && now - it.lastSavedAtMillis in 0..CORRECTION_WINDOW_MILLIS)
            it.copy(corrected = it.corrected + 1, savedRecordIds = it.savedRecordIds - recordId)
        else it
    }

    fun summary(traces: List<AssistantTurnTrace>) = AssistantTraceSummary(
        turns = traces.size,
        saved = traces.sumOf { it.saved },
        undone = traces.sumOf { it.undone },
        corrected = traces.sumOf { it.corrected },
        tokensPerTurn = if (traces.isEmpty()) 0 else traces.sumOf { it.inputTokens + it.outputTokens } / traces.size,
        fullestContext = traces.filter { it.contextLimit > 0 && it.peakContextTokens > 0 }
            .maxOfOrNull { it.peakContextTokens.toDouble() / it.contextLimit }
    )

    fun encode(traces: List<AssistantTurnTrace>): String = JSONArray().apply {
        traces.forEach { trace ->
            put(JSONObject()
                .put("id", trace.id).put("startedAtMillis", trace.startedAtMillis).put("promptVersion", trace.promptVersion)
                .put("modelId", trace.modelId).put("backend", trace.backend).put("contextTokens", trace.contextTokens)
                .put("maxOutputTokens", trace.maxOutputTokens).put("maxToolCalls", trace.maxToolCalls)
                .put("tools", JSONArray().apply {
                    trace.tools.forEach { put(JSONObject().put("name", it.name).put("arguments", it.arguments).put("resultCharacters", it.resultCharacters).put("status", it.status)) }
                })
                .put("peakContextTokens", trace.peakContextTokens).put("contextLimit", trace.contextLimit)
                .put("inputTokens", trace.inputTokens).put("outputTokens", trace.outputTokens).put("milliseconds", trace.milliseconds)
                .put("outcome", trace.outcome).put("cards", trace.cards).put("saved", trace.saved).put("undone", trace.undone)
                .put("corrected", trace.corrected).put("savedRecordIds", JSONArray(trace.savedRecordIds))
                .put("savedMessageIds", JSONArray(trace.savedMessageIds)).put("lastSavedAtMillis", trace.lastSavedAtMillis))
        }
    }.toString()

    fun decode(text: String): List<AssistantTurnTrace> {
        val array = JSONArray(text)
        fun JSONArray.strings() = (0 until length()).map { getString(it) }
        return (0 until array.length()).map { index ->
            val value = array.getJSONObject(index)
            val tools = value.optJSONArray("tools") ?: JSONArray()
            AssistantTurnTrace(
                id = value.getString("id"), startedAtMillis = value.getLong("startedAtMillis"), promptVersion = value.optInt("promptVersion"),
                modelId = value.optString("modelId"), backend = value.optString("backend"), contextTokens = value.optInt("contextTokens"),
                maxOutputTokens = value.optInt("maxOutputTokens"), maxToolCalls = value.optInt("maxToolCalls"),
                tools = (0 until tools.length()).map { tools.getJSONObject(it) }.map {
                    AssistantToolTrace(it.getString("name"), it.optString("arguments"), it.optInt("resultCharacters"), it.optString("status"))
                },
                peakContextTokens = value.optInt("peakContextTokens"), contextLimit = value.optInt("contextLimit"),
                inputTokens = value.optLong("inputTokens"), outputTokens = value.optLong("outputTokens"), milliseconds = value.optLong("milliseconds"),
                outcome = value.optString("outcome"), cards = value.optInt("cards"), saved = value.optInt("saved"), undone = value.optInt("undone"),
                corrected = value.optInt("corrected"),
                savedRecordIds = value.optJSONArray("savedRecordIds")?.strings().orEmpty(),
                savedMessageIds = value.optJSONArray("savedMessageIds")?.strings().orEmpty(),
                lastSavedAtMillis = value.optLong("lastSavedAtMillis")
            )
        }
    }
}

/** Keeps the turn traces encrypted with the phone's local key, like the assistant telemetry. */
class AssistantTraceStore(context: Context) {
    private val preferences = context.getSharedPreferences("finance_assistant_traces_v1", Context.MODE_PRIVATE)
    private val cipher = LocalCipher()

    @Synchronized
    fun load(): List<AssistantTurnTrace> {
        val encrypted = preferences.getString(KEY, null) ?: return emptyList()
        return runCatching { AssistantTraces.decode(cipher.decrypt(encrypted)) }.getOrDefault(emptyList())
    }

    @Synchronized
    fun change(block: (List<AssistantTurnTrace>) -> List<AssistantTurnTrace>): List<AssistantTurnTrace> {
        val next = block(load())
        preferences.edit().putString(KEY, cipher.encrypt(AssistantTraces.encode(next))).apply()
        return next
    }

    fun clear() { preferences.edit().clear().apply() }

    private companion object { const val KEY = "traces_ciphertext" }
}
