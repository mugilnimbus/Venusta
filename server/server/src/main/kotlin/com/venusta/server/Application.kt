package com.venusta.server

import com.venusta.server.accounts.AccountDeletion
import com.venusta.server.accounts.AccountStore
import com.venusta.server.accounts.RegistrationInvites
import com.venusta.server.accounts.accountRoutes
import com.venusta.server.accounts.registrationInviteRoutes
import com.venusta.server.accounts.signInRoutes
import com.venusta.server.auth.SessionStore
import com.venusta.server.dashboard.DashboardAccess
import com.venusta.server.dashboard.dashboardAccountRoutes
import com.venusta.server.dashboard.dashboardPages
import com.venusta.server.dashboard.dashboardSignInRoutes
import com.venusta.server.database.Database
import com.venusta.server.groups.GroupStore
import com.venusta.server.groups.groupRoutes
import com.venusta.server.http.AbuseLimiter
import com.venusta.server.http.TrustedProxy
import com.venusta.server.http.TrustedProxyKey
import com.venusta.server.http.installErrorAnswers
import com.venusta.server.http.installRequestChecks
import com.venusta.server.http.installRequestLog
import com.venusta.server.http.onEveryAnswer
import com.venusta.server.inference.EngineClient
import com.venusta.server.inference.EngineSettingsFiles
import com.venusta.server.inference.InferenceAdminService
import com.venusta.server.inference.InferenceSessionRegistry
import com.venusta.server.inference.inferenceAdminRoutes
import com.venusta.server.inference.inferenceRoutes
import com.venusta.server.monitoring.Metrics
import com.venusta.server.monitoring.healthRoutes
import com.venusta.server.monitoring.journeyOf
import com.venusta.server.setup.ServerSetupService
import com.venusta.server.setup.setupRoutes
import com.venusta.server.speech.MAX_SPEECH_BYTES
import com.venusta.server.speech.SpeechEngine
import com.venusta.server.speech.speechRoutes
import com.venusta.server.sync.MAX_SYNC_REQUEST_BYTES
import com.venusta.server.sync.SyncStore
import com.venusta.server.sync.syncRoutes
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationStopped
import io.ktor.server.application.install
import io.ktor.server.application.log
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import java.nio.file.Path
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json

fun main() {
    val config = ServerConfig.fromEnvironment()
    embeddedServer(Netty, host = "0.0.0.0", port = config.port) { module(config) }.start(wait = true)
}

/** Builds every component once and connects them. No other file knows all of them. */
internal fun Application.module(config: ServerConfig) {
    val database = Database(config)
    val sessions = SessionStore(database)
    val accounts = AccountStore(database)
    val deletion = AccountDeletion(database).also { it.purgeExpired() }
    val invites = RegistrationInvites(database)
    val access = DashboardAccess(config.adminKey)
    val limiter = AbuseLimiter()
    val metrics = Metrics()
    val configDirectory = Path.of(config.inferenceConfigDirectory)
    val engine = EngineClient(config.inferenceBaseUrl)
    val chats = InferenceSessionRegistry(config.inferenceSessionIdleMinutes.coerceIn(5, 240) * 60_000L, config.inferenceMaxSessionsPerUser.coerceIn(1, 8))
    val models = InferenceAdminService(EngineSettingsFiles(configDirectory, Path.of(config.inferenceModelsDirectory)), engine, chats)

    attributes.put(TrustedProxyKey, TrustedProxy(config.trustedProxyHost, config.ownerTailscaleLogin))
    startHousekeeping(database, deletion, engine, models)

    install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true; encodeDefaults = true }) }
    installRequestLog()
    onEveryAnswer { method, path, status, millis -> journeyOf(method, path)?.let { metrics.record(it, status, millis) } }
    installErrorAnswers()
    installRequestChecks(largeBodies = mapOf("/v1/sync/push" to MAX_SYNC_REQUEST_BYTES, "/v1/speech/transcribe" to MAX_SPEECH_BYTES))

    routing {
        healthRoutes(config, database, sessions, accounts, access, metrics)
        signInRoutes(sessions, accounts, limiter)
        accountRoutes(sessions, accounts, deletion, limiter)
        registrationInviteRoutes(sessions, invites, config.adminKey, limiter)
        groupRoutes(sessions, GroupStore(database), limiter)
        syncRoutes(sessions, SyncStore(database), limiter)
        inferenceRoutes(sessions, limiter, chats, engine, models)
        speechRoutes(sessions, limiter, SpeechEngine(config.speechBaseUrl))
        dashboardPages()
        dashboardSignInRoutes(config, access, limiter)
        dashboardAccountRoutes(config, access, accounts, deletion, invites)
        inferenceAdminRoutes(access, limiter, models)
        setupRoutes(access, limiter, ServerSetupService(configDirectory))
    }
}

/** Empties the Trash every hour and stops an idle model, until the server stops. */
private fun Application.startHousekeeping(database: Database, deletion: AccountDeletion, engine: EngineClient, models: InferenceAdminService) {
    val timer = Executors.newSingleThreadScheduledExecutor { task -> Thread(task, "venusta-housekeeping").apply { isDaemon = true } }
    timer.scheduleWithFixedDelay({ runCatching { deletion.purgeExpired() }.onFailure { log.error("Trash purge failed", it) } }, 1, 1, TimeUnit.HOURS)
    // The engine is a separate container; when it is not running, the check fails quietly.
    timer.scheduleWithFixedDelay({
        runCatching { engine.unloadIdle(models.settings().idleUnloadSeconds) }
            .onSuccess { stopped -> if (stopped.isNotEmpty()) log.info("Unloaded idle model {}; GPU memory is free", stopped.joinToString()) }
    }, 15, 15, TimeUnit.SECONDS)
    monitor.subscribe(ApplicationStopped) {
        timer.shutdownNow()
        database.close()
    }
}
