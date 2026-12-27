package com.venusta.app.assistant

import com.venusta.app.data.FinanceState
import com.venusta.app.data.TransactionType
import java.time.LocalDate
import org.json.JSONObject

/** Settings the assistant must never touch; asking for them ends in an answer, not a retry. */
private val SECURITY_WORDS = listOf("lock", "password", "biometric", "fingerprint", "server", "sync", "backup", "restore", "import", "erase", "wipe", "reset", "sign", "login", "logout", "account", "privacy", "security", "cloud")

/** A basic app setting. It changes at once (no card), and the chat shows Undo. */
internal fun changeSetting(args: JSONObject, state: FinanceState, today: LocalDate): AssistantToolResult {
    args.requireOnly("setting", "value")
    var key = args.optionalReference("setting")?.lowercase()?.replace(' ', '_')?.replace('-', '_')
        ?.let { word -> when (word) { "theme", "colour", "colour_theme", "color_theme" -> "color"; "dark_mode", "light_mode", "appearance" -> "mode"; "currency_code" -> "currency"; "owner_name", "my_name" -> "name"; else -> word } }
    if (key != null && SECURITY_WORDS.any { key!!.contains(it) }) throw ToolContractException(
        "NOT_ALLOWED", "'$key' is a security setting, which only the user changes.",
        "Give a final answer: the user changes it in Settings. Do not say it changed.", retryable = false
    )
    var raw = args.optionalReference("value") ?: throw ToolContractException("MISSING_ARGUMENT", "value is required.", "Send the new value.")
    if (key in setOf("home_panel", "panel", "home", "home_panels")) {
        val parts = raw.lowercase().split('|', ' ', ':', '=', ',').filter { it.isNotBlank() }
        val panel = parts.firstOrNull { it in AssistantSettings.panels } ?: throw ToolContractException(
            "INVALID_ENUM", "Name the panel.", "Send setting=<panel> value=on|off, where panel is ${AssistantSettings.panels.keys.joinToString("|")}."
        )
        key = panel
        raw = parts.lastOrNull { it != panel } ?: raw
    }
    if (key == null || key !in AssistantSettings.keys) throw ToolContractException(
        "INVALID_ENUM", "setting '${key.orEmpty()}' cannot be changed by the assistant.",
        "Use setting=${AssistantSettings.keys.joinToString("|")}. Sign-in, server, sync, backup, app lock and erasing data stay with the user in Settings."
    )
    // "Theme: dark" means light or dark mode, not a colour.
    if (key == "color" && raw.trim().lowercase() in setOf("light", "dark", "system", "auto", "pearl", "night")) key = "mode"
    val after = AssistantSettings.normalize(key, raw).getOrElse { throw ToolContractException("INVALID_ARGUMENT", "value '$raw' is not valid for $key.", it.message ?: "Send a valid value.") }
    val before = AssistantSettings.current(state, key)
    if (before == after) throw ToolContractException("NO_CHANGE", "${AssistantSettings.label(key)} is already ${AssistantSettings.text(key, after)}.", "Reply final and say so.", retryable = false)
    val change = AssistantSettingChange(key, AssistantSettings.label(key), before, after)
    val draft = AssistantEntryDraft(
        source = AssistantEntrySource.CHAT, type = TransactionType.EXPENSE, amountMinor = 0, category = "", accountId = "", accountName = "",
        date = today, note = "", setting = change
    )
    return AssistantToolResult(
        JSONObject().put("status", "OK").put("tool", "change_setting").put("applied", true)
            .put("setting", key).put("from", AssistantSettings.text(key, before)).put("to", AssistantSettings.text(key, after))
            .put("next", "Venusta applies it now, and the user can undo it. Reply type=final in one short sentence.").toString(),
        draft = draft
    )
}
