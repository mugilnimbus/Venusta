package com.venusta.app.ui.assistant

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import com.venusta.app.assistant.matches

/**
 * Shows a model reply with the small Markdown subset that models write in chat: **bold**, *italic*,
 * `code`, bullet and numbered lists, and headings. Links show their text only, so nothing in a reply
 * is clickable. Anything else stays as plain text.
 */
internal fun chatMarkdown(text: String): AnnotatedString = buildAnnotatedString {
    text.lines().forEachIndexed { index, raw ->
        if (index > 0) append('\n')
        val indent = raw.length - raw.trimStart().length
        val line = raw.trimStart()
        val bullet = BULLET.matchEntire(line)
        val heading = HEADING.matchEntire(line)
        when {
            bullet != null -> {
                append("    ".repeat(minOf(indent / 2, 3)))
                append("•  ")
                inline(bullet.groupValues[1])
            }
            heading != null -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { inline(heading.groupValues[1]) }
            HORIZONTAL_RULE.matches(line) -> Unit
            else -> {
                append(" ".repeat(minOf(indent, 8)))
                inline(line)
            }
        }
    }
}

private fun AnnotatedString.Builder.inline(text: String) {
    var i = 0
    while (i < text.length) {
        val rest = text.substring(i)
        val match = INLINE.find(rest)?.takeIf { it.range.first == 0 }
        if (match == null) {
            // Copy up to the next possible marker in one step.
            val next = MARKERS.find(rest, 1)?.range?.first ?: rest.length
            append(rest.substring(0, next))
            i += next
            continue
        }
        val (bold, boldUnder, italic, code, linkText) = match.destructured
        when {
            bold.isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { inline(bold) }
            boldUnder.isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { inline(boldUnder) }
            italic.isNotEmpty() -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { inline(italic) }
            code.isNotEmpty() -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(code) }
            else -> inline(linkText)
        }
        i += match.value.length
    }
}

/** "* item", "- item" or "+ item". Numbered items stay as written. */
private val BULLET = Regex("""[*+-]\s+(.*)""")
private val HEADING = Regex("""#{1,6}\s+(.*?)\s*#*""")
private val HORIZONTAL_RULE = Regex("""(?:-{3,}|\*{3,}|_{3,})""")
private val INLINE = Regex("""\*\*(.+?)\*\*|__(.+?)__|\*(?!\s)([^*]+?)(?<!\s)\*|`([^`]+)`|\[([^\]]+)]\([^)\s]+\)""")
private val MARKERS = Regex("""[*_`\[]""")
