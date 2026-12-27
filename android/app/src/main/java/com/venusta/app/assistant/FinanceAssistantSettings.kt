package com.venusta.app.assistant

import android.content.Context
import com.venusta.app.ai.AiInferenceUsage
import com.venusta.app.data.LocalCipher
import org.json.JSONObject

enum class FinanceAssistantResponseStyle(val label: String, val instruction: String) {
    NATURAL("Natural", "Use warm, direct everyday language. Avoid robotic labels and unnecessary repetition."),
    CONCISE("Concise", "Be brief and direct while remaining clear."),
    DETAILED("Detailed", "Explain what the trusted result means and include useful context without inventing values.")
}

enum class FinanceAssistantInferenceLocation(val label: String, val description: String) {
    AUTOMATIC(
        "Automatic",
        "Prefer your private server when it is ready, otherwise start a new on-device session. A running session never changes backend."
    ),
    ON_DEVICE("On device", "Run the model chosen in Nimbus AI on this phone."),
    PRIVATE_SERVER("Private server", "Stream through your signed-in Venusta server over its existing private connection.")
}

/** What the model may use before it is known how large its context is; Nimbus AI and the server set the real size. */
const val ASSISTANT_CONTEXT_TOKENS = 8_192
/** Room for one reply of the assistant on this phone. */
const val ASSISTANT_REPLY_TOKENS = 384

data class FinanceAssistantSettings(
    val responseStyle: FinanceAssistantResponseStyle = FinanceAssistantResponseStyle.NATURAL,
    val inferenceLocation: FinanceAssistantInferenceLocation = FinanceAssistantInferenceLocation.AUTOMATIC,
    val maxToolCalls: Int = 6,
    val showTechnicalDetails: Boolean = true
)

class FinanceAssistantSettingsStore(context: Context) {
    private val preferences = context.getSharedPreferences("finance_assistant_settings_v1", Context.MODE_PRIVATE)

    fun load(): FinanceAssistantSettings {
        val defaults = FinanceAssistantSettings()
        fun stored(key: String) = preferences.getString(key, null)
        return FinanceAssistantSettings(
            responseStyle = FinanceAssistantResponseStyle.entries.firstOrNull { it.name == stored("response_style") } ?: defaults.responseStyle,
            inferenceLocation = FinanceAssistantInferenceLocation.entries.firstOrNull { it.name == stored("inference_location") } ?: defaults.inferenceLocation,
            maxToolCalls = preferences.getInt("max_tool_calls", defaults.maxToolCalls).coerceIn(1, 10),
            showTechnicalDetails = preferences.getBoolean("show_technical_details", defaults.showTechnicalDetails)
        )
    }

    fun save(value: FinanceAssistantSettings) {
        preferences.edit()
            .putString("response_style", value.responseStyle.name)
            .putString("inference_location", value.inferenceLocation.name)
            .putInt("max_tool_calls", value.maxToolCalls.coerceIn(1, 10))
            .putBoolean("show_technical_details", value.showTechnicalDetails)
            .apply()
    }

    fun restoreDefaults(): FinanceAssistantSettings = FinanceAssistantSettings().also(::save)
}

data class AssistantLifetimeTelemetry(
    val requestCount: Long = 0,
    val localRequestCount: Long = 0,
    val remoteRequestCount: Long = 0,
    val inputTokens: Long = 0,
    val cachedInputTokens: Long = 0,
    val outputTokens: Long = 0,
    val totalTokens: Long = 0,
    val generationMilliseconds: Long = 0
)

class AssistantTelemetryStore(context: Context) {
    private val preferences = context.getSharedPreferences("finance_assistant_telemetry_v1", Context.MODE_PRIVATE)
    private val cipher = LocalCipher()

    fun load(): AssistantLifetimeTelemetry {
        val encrypted = preferences.getString("telemetry_ciphertext", null)
        if (!encrypted.isNullOrBlank()) return runCatching {
            JSONObject(cipher.decrypt(encrypted)).let { value ->
                AssistantLifetimeTelemetry(
                    requestCount = value.optLong("requestCount"),
                    localRequestCount = value.optLong("localRequestCount"),
                    remoteRequestCount = value.optLong("remoteRequestCount"),
                    inputTokens = value.optLong("inputTokens"),
                    cachedInputTokens = value.optLong("cachedInputTokens"),
                    outputTokens = value.optLong("outputTokens"),
                    totalTokens = value.optLong("totalTokens"),
                    generationMilliseconds = value.optLong("generationMilliseconds")
                )
            }
        }.getOrDefault(AssistantLifetimeTelemetry())
        return AssistantLifetimeTelemetry()
    }

    @Synchronized
    fun record(usage: AiInferenceUsage): AssistantLifetimeTelemetry {
        val current = load()
        val remote = usage.backend.contains("Private server", ignoreCase = true)
        val updated = current.copy(
            requestCount = current.requestCount + 1,
            localRequestCount = current.localRequestCount + if (remote) 0 else 1,
            remoteRequestCount = current.remoteRequestCount + if (remote) 1 else 0,
            inputTokens = current.inputTokens + usage.promptTokens,
            cachedInputTokens = current.cachedInputTokens + usage.cachedPromptTokens,
            outputTokens = current.outputTokens + usage.outputTokens,
            totalTokens = current.totalTokens + usage.totalTokens,
            generationMilliseconds = current.generationMilliseconds + usage.generationMilliseconds
        )
        val plain = JSONObject()
            .put("requestCount", updated.requestCount)
            .put("localRequestCount", updated.localRequestCount)
            .put("remoteRequestCount", updated.remoteRequestCount)
            .put("inputTokens", updated.inputTokens)
            .put("cachedInputTokens", updated.cachedInputTokens)
            .put("outputTokens", updated.outputTokens)
            .put("totalTokens", updated.totalTokens)
            .put("generationMilliseconds", updated.generationMilliseconds)
            .toString()
        preferences.edit()
            .putString("telemetry_ciphertext", cipher.encrypt(plain))
            .apply()
        return updated
    }

    fun reset(): AssistantLifetimeTelemetry {
        preferences.edit().clear().apply()
        return AssistantLifetimeTelemetry()
    }
}
