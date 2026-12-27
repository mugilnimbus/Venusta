package com.venusta.app.assistant

import com.venusta.app.data.TransactionType
import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject

internal fun changeResult(today: LocalDate, tool: String, change: AssistantRecordChange, warnings: List<String> = emptyList()): AssistantToolResult {
    val draft = AssistantEntryDraft(
        source = AssistantEntrySource.CHAT, type = TransactionType.EXPENSE, amountMinor = 0, category = "", accountId = "", accountName = "",
        date = today, note = "", warnings = warnings, change = change
    )
    val card = JSONObject().put("title", change.title).put("subject", change.subject)
        .put("changes", JSONArray(change.rows.map { "${it.label}: ${it.before ?: "-"} -> ${it.after ?: "-"}" }))
    return AssistantToolResult(
        JSONObject().put("status", "OK").put("tool", tool).put("saved", false).put("card", card).put("warnings", JSONArray(warnings))
            .put("next", "This change is proposed to the user; nothing has changed yet. You will be told when they confirm or cancel it. If the user asked for more, call the next tool; otherwise return type=final.")
            .toString(),
        draft = draft
    )
}

/** Every add tool answers the same way: the card is ready, not saved, and the model may add the next entry. */
internal fun cardResult(tool: String, card: JSONObject, draft: AssistantEntryDraft) = AssistantToolResult(
    JSONObject().put("status", "OK").put("tool", tool).put("saved", false).put("card", card)
        .put("warnings", JSONArray(draft.warnings))
        .put("next", "This card is proposed to the user. It is not in the ledger until the user taps Save; you will be told when they save or cancel it. " +
            "To change it in a later message, call this add tool again with every value; the new card replaces it. " +
            "If the user's message names another entry, call its add tool now; otherwise return type=final.")
        .toString(),
    draft = draft
)
