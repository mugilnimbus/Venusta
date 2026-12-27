package com.venusta.server.dashboard

import io.ktor.client.request.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlin.test.Test
import kotlin.test.assertEquals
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

    @Test fun `every file the page names is served`() = testApplication {
        application { routing { dashboardPages() } }
        Regex("\"(/dashboard/[a-z.]+)\"").findAll(file("index.html")).map { it.groupValues[1] }.toSet().forEach { path ->
            assertEquals(200, client.get(path).status.value, path)
        }
    }
}
