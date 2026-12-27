package com.venusta.app.assistant

import com.venusta.app.ledger.minorInput
import com.venusta.app.ledger.money
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

enum class ChartType { BAR, LINE, PIE }

/** One value of a chart, in hundredths like every amount of the ledger. */
@Serializable
data class ChartPoint(val label: String, val valueMinor: Long)

/** A chart in the chat. [AssistantChartTool] makes it from the records; the model never sends an amount of a record. */
@Serializable
data class AssistantChart(
    val type: ChartType,
    val title: String,
    /** What the values cover, such as "2026-12-01 to 2026-12-27". */
    val subtitle: String = "",
    /** The currency of the values, or null for plain numbers. */
    val currencyCode: String? = null,
    val points: List<ChartPoint>
) {
    /** A value as the chart shows it, such as "€12.00" or "3". */
    fun shown(valueMinor: Long): String =
        currencyCode?.let { money(valueMinor, it) } ?: minorInput(valueMinor).removeSuffix(".00")

    fun encode(): String = json.encodeToString(serializer(), this)

    companion object {
        private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
        fun decode(raw: String?): AssistantChart? = raw?.let { runCatching { json.decodeFromString(serializer(), it) }.getOrNull() }
    }
}
