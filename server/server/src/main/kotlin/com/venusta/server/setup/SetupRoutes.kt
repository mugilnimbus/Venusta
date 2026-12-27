package com.venusta.server.setup

import com.venusta.server.dashboard.DashboardAccess
import com.venusta.server.dashboard.requireOwner
import com.venusta.server.http.ADMIN_POLICY
import com.venusta.server.http.AbuseLimiter
import com.venusta.server.http.clientAddress
import com.venusta.server.http.enforceRateLimit
import io.ktor.server.application.call
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post

internal fun Route.setupRoutes(access: DashboardAccess, limiter: AbuseLimiter, service: ServerSetupService) {
    get("/v1/dashboard/admin/setup") {
        if (!call.requireOwner(access)) return@get
        call.respond(service.state())
    }
    post("/v1/dashboard/admin/setup/plan") {
        if (!call.requireOwner(access)) return@post
        if (!call.enforceRateLimit(limiter, "dashboard-setup-plan", call.clientAddress(), ADMIN_POLICY)) return@post
        call.respond(service.plan(call.receive<SetupPlanRequest>()))
    }
    delete("/v1/dashboard/admin/setup/plan") {
        if (!call.requireOwner(access)) return@delete
        call.respond(service.clear())
    }
}
