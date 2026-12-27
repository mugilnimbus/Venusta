package com.venusta.server.dashboard

import com.venusta.server.http.noStore
import io.ktor.http.ContentType
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get

/** The dashboard's own files. The page loads nothing from elsewhere. */
internal fun Route.dashboardPages() {
    get("/dashboard") { call.respondPage("index.html", ContentType.Text.Html) }
    get("/dashboard/app.css") { call.respondPage("app.css", ContentType.Text.CSS) }
    get("/dashboard/admin.css") { call.respondPage("admin.css", ContentType.Text.CSS) }
    get("/dashboard/app.js") { call.respondPage("app.js", ContentType.Application.JavaScript) }
    get("/dashboard/icon.svg") { call.respondPage("icon.svg", ContentType.Image.SVG) }
}

private suspend fun ApplicationCall.respondPage(name: String, contentType: ContentType) {
    val text = requireNotNull(javaClass.classLoader.getResourceAsStream("dashboard/$name")) { "Dashboard resource is missing: $name" }
        .bufferedReader().use { it.readText() }
    response.headers.append("Content-Security-Policy", "default-src 'self'; img-src 'self' data:; style-src 'self'; script-src 'self'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'")
    response.headers.append("X-Content-Type-Options", "nosniff")
    noStore()
    respondText(text, contentType)
}
