package com.venusta.server

import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

private val setupJson = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }

/** A model that setup can download; the same file lists them for setup (model-catalog.json). */
@Serializable
internal data class CatalogModel(
    val key: String,
    val title: String,
    val note: String,
    val repo: String,
    val revision: String,
    val file: String,
    val size: Long,
    val sha256: String
)

/** The choices that need Docker on the server computer. Setup applies them; the dashboard can only plan them. */
@Serializable
internal data class SetupChoices(
    /** host (this computer's Tailscale) | container (Tailscale container) | none */
    val phoneAccess: String,
    val serverAi: Boolean,
    val backupDays: Int,
    /** A catalog key to download and make the server model, or null. */
    val downloadModel: String? = null
)

@Serializable
internal data class SetupState(
    val current: SetupChoices,
    val planned: SetupChoices?,
    /** What applying the plan does, one line each. */
    val changes: List<String>,
    /** Run in the server folder on the server computer to apply the plan. */
    val command: String,
    val catalog: List<CatalogModel>
)

@Serializable internal data class SetupPlanRequest(val choices: SetupChoices, val save: Boolean = true)

/**
 * The dashboard side of setup. The API has no Docker access, so it keeps a plan that setup applies
 * (`uv run scripts/venusta.py setup`), and explains what each planned change does.
 */
internal class ServerSetupService(
    configDirectory: Path,
    private val env: (String) -> String? = System::getenv,
    val catalog: List<CatalogModel> = loadCatalog()
) {
    private val planPath = configDirectory.resolve("setup-plan.json")

    fun current(): SetupChoices = SetupChoices(
        phoneAccess = env("PHONE_ACCESS")?.trim()?.takeIf { it in PHONE_ACCESS } ?: "none",
        serverAi = env("SERVER_AI")?.trim() == "on",
        backupDays = env("BACKUP_RETENTION_DAYS")?.trim()?.toIntOrNull()?.takeIf { it in BACKUP_DAYS } ?: 30
    )

    fun state(): SetupState {
        val planned = readPlan()
        return SetupState(current(), planned, planned?.let { changes(current(), it) }.orEmpty(), COMMAND, catalog)
    }

    /** Explains the plan; with [save], keeps it for setup. A plan with no change clears the stored one. */
    fun plan(request: SetupPlanRequest): SetupState {
        val choices = validate(request.choices)
        val changes = changes(current(), choices)
        if (request.save) {
            if (changes.isEmpty()) clear() else {
                Files.createDirectories(planPath.parent)
                val temp = planPath.resolveSibling("${planPath.fileName}.tmp")
                Files.writeString(temp, setupJson.encodeToString(choices), StandardCharsets.UTF_8)
                Files.move(temp, planPath, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            }
            return state()
        }
        return SetupState(current(), choices, changes, COMMAND, catalog)
    }

    fun clear(): SetupState {
        Files.deleteIfExists(planPath)
        return state()
    }

    fun changes(current: SetupChoices, planned: SetupChoices): List<String> = buildList {
        if (planned.phoneAccess != current.phoneAccess) add(
            when (planned.phoneAccess) {
                "container" -> "Phone access moves to a Tailscale container. Setup pulls the Tailscale image, starts the container and asks for a new one-time Tailscale auth key. The phone server address changes, so each phone must sign in again with the new address."
                "host" -> "Phone access moves to this computer's Tailscale. Setup removes the Tailscale container. The phone server address changes, so each phone must sign in again with the new address."
                else -> "Phones can no longer reach the server. Setup removes the phone access until you choose it again."
            }
        )
        if (planned.serverAi != current.serverAi) add(
            if (planned.serverAi) "Setup pulls the inference image and starts the server AI container. It needs an NVIDIA GPU."
            else "Setup removes the server AI container. Phones use the AI on the phone. Model files stay on disk."
        )
        planned.downloadModel?.let { key ->
            val model = catalog.first { it.key == key }
            add("Setup downloads ${model.title} (${gigabytes(model.size)}) from Hugging Face, checks its checksum, and makes it the server model.")
        }
        if (planned.backupDays != current.backupDays) add(
            if (planned.backupDays < current.backupDays) "Backups older than ${planned.backupDays} days are deleted at the next daily backup."
            else "Daily backups are kept for ${planned.backupDays} days. This uses more disk space."
        )
    }

    private fun validate(value: SetupChoices): SetupChoices {
        require(value.phoneAccess in PHONE_ACCESS) { "Choose host, container or none for phone access" }
        require(value.backupDays in BACKUP_DAYS) { "Backups must be kept for 1-3650 days" }
        require(value.downloadModel == null || catalog.any { it.key == value.downloadModel }) { "Choose a model from the list" }
        require(value.downloadModel == null || value.serverAi) { "Turn on server AI to download a model for it" }
        return value
    }

    private fun readPlan(): SetupChoices? = runCatching {
        setupJson.decodeFromString<SetupChoices>(Files.readString(planPath))
    }.getOrNull()

    companion object {
        const val COMMAND = "uv run scripts/venusta.py setup"
        private val PHONE_ACCESS = setOf("host", "container", "none")
        private val BACKUP_DAYS = 1..3650

        fun loadCatalog(): List<CatalogModel> = ServerSetupService::class.java.getResourceAsStream("/model-catalog.json")
            ?.use { setupJson.decodeFromString<List<CatalogModel>>(it.readBytes().decodeToString()) }
            .orEmpty()

        private fun gigabytes(bytes: Long) = "%.1f GB".format(java.util.Locale.ROOT, bytes / 1_000_000_000.0)
    }
}

internal fun Route.serverSetupRoutes(access: DashboardAccess, limiter: AbuseLimiter, service: ServerSetupService) {
    suspend fun io.ktor.server.application.ApplicationCall.signedIn(): Boolean {
        if (access.isAuthenticated(request.cookies["venusta_dashboard_admin"])) return true
        respond(HttpStatusCode.Unauthorized, ApiError("ADMIN_SIGN_IN_REQUIRED", "Open the owner dashboard again or enter the administrator key"))
        return false
    }
    get("/v1/dashboard/admin/setup") {
        if (!call.signedIn()) return@get
        call.noStoreHeader()
        call.respond(service.state())
    }
    post("/v1/dashboard/admin/setup/plan") {
        if (!call.signedIn()) return@post
        if (!call.enforceRateLimit(limiter, "dashboard-setup-plan", call.clientAddress(), ADMIN_POLICY)) return@post
        val request = call.receive<SetupPlanRequest>()
        call.noStoreHeader()
        call.respond(service.plan(request))
    }
    delete("/v1/dashboard/admin/setup/plan") {
        if (!call.signedIn()) return@delete
        call.noStoreHeader()
        call.respond(service.clear())
    }
}
