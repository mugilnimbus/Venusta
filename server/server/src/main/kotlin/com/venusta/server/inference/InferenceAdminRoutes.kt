package com.venusta.server.inference

import com.venusta.server.dashboard.DashboardAccess
import com.venusta.server.dashboard.requireOwner
import com.venusta.server.http.ADMIN_POLICY
import com.venusta.server.http.AbuseLimiter
import com.venusta.server.http.clientAddress
import com.venusta.server.http.enforceRateLimit
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.call
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun Route.inferenceAdminRoutes(access: DashboardAccess, limiter: AbuseLimiter, service: InferenceAdminService) {
    /** One change by the owner, at most as often as [ADMIN_POLICY] allows. */
    fun change(path: String, limit: String, status: HttpStatusCode = HttpStatusCode.OK, apply: suspend (ApplicationCall) -> InferenceAdminState) =
        post("/v1/dashboard/admin/inference/$path") {
            if (!call.requireOwner(access)) return@post
            if (!call.enforceRateLimit(limiter, "dashboard-inference-$limit", call.clientAddress(), ADMIN_POLICY)) return@post
            call.respond(status, withContext(Dispatchers.IO) { apply(call) })
        }

    get("/v1/dashboard/admin/inference") {
        if (!call.requireOwner(access)) return@get
        val reload = call.request.queryParameters["reload"] == "1"
        call.respond(withContext(Dispatchers.IO) { service.state(reload) })
    }
    change("settings", "settings") { service.update(it.receive<EngineSettings>()) }
    change("restore", "restore") { service.restoreDefaults() }
    change("download", "download", HttpStatusCode.Accepted) { service.download(it.receive<InferenceModelDownloadRequest>().model) }
    change("model-action", "action") { service.action(it.receive<InferenceModelActionRequest>()) }
}
