package com.venusta.server.dashboard

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class DashboardPagesTest {
    private fun file(name: String) = assertNotNull(javaClass.classLoader.getResource("dashboard/$name")).readText()

    @Test fun `the page loads nothing from another site`() {
        val html = file("index.html")
        assertTrue("/dashboard/app.js" in html && "src=\"/dashboard/icon.svg\"" in html)
        assertFalse(Regex("(src|href)=\"https?://").containsMatchIn(html))
        // The logo is inside the icon file.
        assertTrue("href=\"data:image/png;base64," in file("icon.svg"))
    }
}
