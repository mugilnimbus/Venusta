package com.venusta.app.ui.assistant

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatMarkdownTest {
    private fun styled(text: String, part: String) = chatMarkdown(text).let { shown ->
        val start = shown.text.indexOf(part)
        shown.spanStyles.filter { it.start <= start && it.end >= start + part.length }.map { it.item }
    }

    @Test fun `a bullet list with bold labels shows bullets and bold without stars`() {
        val shown = chatMarkdown("Your accounts:\n* **Bank:** €1,840.00\n* **Cash:** €143.50")
        assertEquals("Your accounts:\n•  Bank: €1,840.00\n•  Cash: €143.50", shown.text)
        assertTrue(styled("* **Bank:** €1", "Bank:").any { it.fontWeight == FontWeight.SemiBold })
    }

    @Test fun `italic code and headings lose their markers`() {
        assertEquals("Total spent", chatMarkdown("## Total spent").text)
        assertTrue(styled("## Total spent", "Total spent").any { it.fontWeight == FontWeight.SemiBold })
        assertEquals("only estimated", chatMarkdown("only *estimated*").text)
        assertTrue(styled("only *estimated*", "estimated").any { it.fontStyle == FontStyle.Italic })
        assertEquals("use ref r1", chatMarkdown("use ref `r1`").text)
        assertTrue(styled("use ref `r1`", "r1").any { it.fontFamily == FontFamily.Monospace })
    }

    @Test fun `a link shows only its text`() {
        assertEquals("see the guide", chatMarkdown("see [the guide](https://example.com)").text)
    }

    @Test fun `numbers and signs that look like markers stay as written`() {
        val plain = "1. Rent €900\n2. Food €250\n-€18.20 refund, 5 * 3 = 15, file_name_here, 2 ** 3"
        assertEquals(plain, chatMarkdown(plain).text)
    }

    @Test fun `nested bullets are indented and rules disappear`() {
        assertEquals("•  Food\n    •  Lunch €12\n", chatMarkdown("- Food\n  - Lunch €12\n---").text)
    }
}
