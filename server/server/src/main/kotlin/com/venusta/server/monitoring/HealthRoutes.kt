package com.venusta.server.monitoring

import com.venusta.server.ServerConfig
import com.venusta.server.accounts.AccountStore
import com.venusta.server.auth.SessionStore
import com.venusta.server.auth.authenticate
import com.venusta.server.dashboard.DashboardAccess
import com.venusta.server.dashboard.requireOwner
import com.venusta.server.database.Database
import com.venusta.server.http.ApiError
import com.venusta.server.http.noStore
import com.venusta.server.http.trustedProxy
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import java.nio.file.Path
import kotlinx.serialization.Serializable

@Serializable data class HealthResponse(
    val status: String,
    val version: String,
    val revision: String,
    val builtAt: String,
    val schemaVersion: Int
)

/** Something the server owner must look at. */
@Serializable internal data class ServerAlert(val kind: String, val message: String)
@Serializable internal data class ServerAlertsResponse(val alerts: List<ServerAlert>)
@Serializable internal data class ServerHealth(val journeys: List<JourneyMetrics>, val backup: BackupStatus)

internal fun Route.healthRoutes(config: ServerConfig, database: Database, sessions: SessionStore, accounts: AccountStore, access: DashboardAccess, metrics: Metrics) {
    fun backup() = backupStatus(Path.of(config.backupDirectory), config.backupIntervalSeconds)
    fun health(status: String) = HealthResponse(status, config.buildVersion, config.buildRevision, config.buildTime, config.schemaVersion)

    get("/health/live") { call.respond(health("live")) }

    get("/health/ready") {
        if (database.ready()) call.respond(health("ready"))
        else call.respond(HttpStatusCode.ServiceUnavailable, ApiError("DATABASE_UNAVAILABLE", "Database is not ready"))
    }

    // On the server computer only: through Tailscale this answers 404 like any unknown path.
    get("/metrics") {
        if (call.trustedProxy.isProxied(call.request.local.remoteAddress)) return@get call.respond(HttpStatusCode.NotFound, ApiError("NOT_FOUND", "Not found"))
        call.respondText(metrics.prometheus(backup()), ContentType.Text.Plain)
    }

    get("/v1/dashboard/admin/health") {
        if (!call.requireOwner(access)) return@get
        call.respond(ServerHealth(metrics.snapshot(), backup()))
    }

    // Issue #18: the server owner's phone shows server alerts after sync. The owner is the first account created.
    get("/v1/server/alerts") {
        val user = call.authenticate(sessions) ?: return@get
        val backup = backup()
        val alerts = if (!backup.ok && accounts.ownerId() == user.userId) listOf(ServerAlert("BACKUP", backup.message)) else emptyList()
        call.noStore()
        call.respond(ServerAlertsResponse(alerts))
    }
}
