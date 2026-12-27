package com.venusta.app.invoice

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle
import java.util.Locale

/** Finds the printed date and time, and decides the order of day and month. */
object InvoiceDates {
    /** Text recognition reads "11:05" as "1l:05" and "10:30" as "1O:30". */
    internal val misreadTime = Regex("(?<!\\S)[0-2lI|oO]?[\\dlI|oO]:[0-5oO][\\dlI|oO](?!\\S)")

    /** Text recognition puts spaces inside numbers: "12.12. 2026", "34, 500.00", "122. 73". */
    internal val spacedDate = Regex("\\b(\\d{1,4})\\s?([-/.])\\s?(\\d{1,2})\\s?\\2[.,]?\\s?(\\d{2,4})\\b")

    private fun strict(pattern: String) = DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(pattern)
        .toFormatter(Locale.ENGLISH).withResolverStyle(ResolverStyle.STRICT)

    private val yearFirst = strict("uuuu/M/d")

    private val dayFirst = listOf(strict("d/M/uuuu"), strict("d/M/uu"))

    private val monthFirstFormats = listOf(strict("M/d/uuuu"), strict("M/d/uu"))

    private val namedMonth = listOf(strict("d MMM uuuu"), strict("d MMMM uuuu"), strict("MMM d uuuu"), strict("MMMM d uuuu"))

    /** Countries that write the month first in numeric dates. */
    internal val monthFirstCountries = setOf("US", "PH", "FM", "MH", "PW")

    /** "Austin TX", "Dayton, OH 45402": the end of an American address. */
    private val usAddress = Regex(
        "\\p{L}{3,},? (?:AL|AK|AZ|AR|CA|CO|CT|DC|DE|FL|GA|HI|IA|ID|IL|IN|KS|KY|LA|MA|MD|ME|MI|MN|MO|MS|MT|NC|ND|NE|NH|NJ|NM|NV|NY|OH|OK|OR|PA|RI|SC|SD|TN|TX|UT|VA|VT|WA|WI|WV|WY)(?: \\d{5}(?:-\\d{4})?)?$",
        RegexOption.MULTILINE
    )

    /** What the invoice itself says about 12/08/2026: true for month first, false for day first, null when it does not say. */
    internal fun printedMonthFirst(text: String): Boolean? = when {
        Regex("[€£₹]|\\b(?:EUR|GBP|INR|CHF)\\b|\\bRs\\.? ?\\d").containsMatchIn(text) -> false
        Regex("\\bUSD\\b|\\bUS\\$").containsMatchIn(text) || ('$' in text && usAddress.containsMatchIn(text)) -> true
        else -> null
    }

    internal val dateRegex = Regex(
        "\\b(?:\\d{4}[-/.]\\d{1,2}[-/.]\\d{1,2}|\\d{1,2}[-/.]\\d{1,2}[-/.]\\d{2,4}|\\d{1,2}\\s+[A-Za-z]{3,9}\\s+\\d{4}|[A-Za-z]{3,9}\\s+\\d{1,2},?\\s+\\d{4})\\b",
        RegexOption.IGNORE_CASE
    )

    internal val timeRegex = Regex("\\b([01]?\\d|2[0-3]):([0-5]\\d)(?::[0-5]\\d)?\\b")

    internal const val NO_DATE_WARNING = "No reliable invoice date was found. Today is selected; change it if needed."

    internal data class FoundDate(val date: LocalDate, val alternative: LocalDate?)

    internal fun findDate(lines: List<String>, monthFirst: Boolean = false): FoundDate? = lines.firstNotNullOfOrNull { line ->
        dateRegex.find(line)?.value?.let { token -> readDate(token, monthFirst) }
    }

    private fun readDate(token: String, monthFirst: Boolean): FoundDate? {
        fun tryAll(text: String, formats: List<DateTimeFormatter>) = formats.firstNotNullOfOrNull { format ->
            try { LocalDate.parse(text, format) } catch (_: DateTimeParseException) { null }
        }
        if (token.any(Char::isLetter)) return tryAll(token.replace(",", " ").replace(Regex("\\s+"), " "), namedMonth)?.let { FoundDate(it, null) }
        val normalized = token.replace('.', '/').replace('-', '/')
        if (Regex("^\\d{4}/").containsMatchIn(normalized)) return tryAll(normalized, listOf(yearFirst))?.let { FoundDate(it, null) }
        // "11.12.2026" is day first wherever dots are used, so it is not ambiguous.
        if ('.' in token) return (tryAll(normalized, dayFirst) ?: tryAll(normalized, monthFirstFormats))?.let { FoundDate(it, null) }
        val preferred = tryAll(normalized, if (monthFirst) monthFirstFormats else dayFirst)
        val other = tryAll(normalized, if (monthFirst) dayFirst else monthFirstFormats)
        return when {
            preferred != null -> FoundDate(preferred, other?.takeIf { it != preferred })
            other != null -> FoundDate(other, null)
            else -> null
        }
    }

    internal fun parseTimeMinute(raw: String): Int? {
        val match = timeRegex.find(raw.trim()) ?: return null
        return match.groupValues[1].toInt() * 60 + match.groupValues[2].toInt()
    }
}
