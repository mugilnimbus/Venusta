package com.venusta.app.invoice

internal fun invoiceOcrQuality(text: String): Int {
    if (text.isBlank()) return 0
    val lines = text.lineSequence().map(String::trim).filter(String::isNotBlank).toList()
    val numericLines = lines.count { Regex("\\d[\\d., ]{1,}").containsMatchIn(it) }
    val receiptWords = lines.count { Regex("(?i)\\b(total|subtotal|tax|vat|amount|date|card|cash)\\b").containsMatchIn(it) }
    return text.count(Char::isLetterOrDigit) + lines.size * 5 + numericLines * 15 + receiptWords * 25
}

data class PositionedInvoiceText(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val height: Int get() = (bottom - top).coerceAtLeast(1)
    val centerY: Int get() = top + height / 2
}

/** ML Kit may return a receipt's description column and price column as separate
 * blocks. Geometry restores the printed rows before deterministic parsing. */
fun reconstructInvoiceRows(lines: List<PositionedInvoiceText>): String {
    data class Row(val parts: MutableList<PositionedInvoiceText>, var top: Int, var bottom: Int) {
        val height: Int get() = (bottom - top).coerceAtLeast(1)
        val centerY: Int get() = top + height / 2
    }

    val rows = mutableListOf<Row>()
    lines.asSequence().filter { it.text.isNotBlank() }.sortedWith(compareBy<PositionedInvoiceText> { it.centerY }.thenBy { it.left }).forEach { line ->
        val row = rows.minByOrNull { kotlin.math.abs(it.centerY - line.centerY) }
            ?.takeIf { candidate ->
                val overlap = (minOf(candidate.bottom, line.bottom) - maxOf(candidate.top, line.top)).coerceAtLeast(0)
                val overlapRatio = overlap.toFloat() / minOf(candidate.height, line.height)
                overlapRatio >= .42f || kotlin.math.abs(candidate.centerY - line.centerY) <= minOf(candidate.height, line.height) / 3
            }
        if (row == null) rows += Row(mutableListOf(line), line.top, line.bottom)
        else {
            row.parts += line
            row.top = minOf(row.top, line.top)
            row.bottom = maxOf(row.bottom, line.bottom)
        }
    }
    return rows.sortedBy { it.centerY }.joinToString("\n") { row ->
        row.parts.sortedBy { it.left }.joinToString(" ") { it.text.trim() }
    }
}
