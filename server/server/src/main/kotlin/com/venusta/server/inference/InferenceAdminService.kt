package com.venusta.server.inference

import java.util.concurrent.atomic.AtomicReference
import kotlinx.serialization.Serializable

@Serializable
internal data class InferenceAdminState(
    val settings: EngineSettings,
    val models: List<EngineModel>,
    val available: Boolean
)

@Serializable internal data class InferenceModelDownloadRequest(val model: String)

@Serializable internal data class InferenceModelActionRequest(val model: String, val action: String)

/** The owner's control of the engine: its settings and its models. A change of either closes the open chats. */
internal class InferenceAdminService(
    private val files: EngineSettingsFiles,
    private val engine: EngineClient,
    private val sessions: InferenceSessionRegistry
) {
    private val current = AtomicReference(files.load().also(files::save))

    fun settings(): EngineSettings = current.get()

    fun state(reload: Boolean = false): InferenceAdminState {
        val models = engine.models(reload)
        return InferenceAdminState(current.get(), models, true)
    }

    fun update(request: EngineSettings): InferenceAdminState {
        val validated = request.validated()
        files.save(validated)
        current.set(validated)
        sessions.closeAll()
        val models = engine.models(reload = true)
        if (models.any { it.id == validated.activeModel }) engine.loadIfNeeded(validated.activeModel, models)
        return InferenceAdminState(validated, engine.models(), true)
    }

    fun restoreDefaults(): InferenceAdminState = update(EngineSettings())

    fun download(model: String): InferenceAdminState {
        val normalized = model.trim()
        require(HUGGING_FACE_MODEL.matches(normalized)) {
            "Use a Hugging Face model in owner/repository or owner/repository:quant form"
        }
        engine.downloadModel(normalized)
        return InferenceAdminState(current.get(), engine.models(), true)
    }

    fun action(request: InferenceModelActionRequest): InferenceAdminState {
        val model = request.model.trim()
        require(model.isNotBlank() && model.length <= 256) { "Choose a valid model" }
        val models = engine.models()
        val selected = models.firstOrNull { it.id == model } ?: throw IllegalArgumentException("Model was not found")
        when (request.action.trim().uppercase()) {
            "ACTIVATE" -> {
                val updated = current.get().copy(activeModel = model)
                files.save(updated)
                current.set(updated)
                sessions.closeAll()
                engine.loadIfNeeded(model, models)
            }
            "LOAD" -> engine.loadIfNeeded(model, models)
            "UNLOAD" -> if (selected.status in RUNNING_MODEL_STATES) engine.unloadModel(model)
            "REMOVE" -> {
                require(selected.removable) { "Only dashboard-downloaded models can be removed" }
                require(model != current.get().activeModel) { "Activate another model before removing this one" }
                if (selected.status in RUNNING_MODEL_STATES) engine.unloadModel(model)
                engine.removeModel(model)
            }
            else -> throw IllegalArgumentException("Unsupported model action")
        }
        return InferenceAdminState(current.get(), engine.models(), true)
    }

    fun activeModelState(): ModelState = engine.modelState(settings().activeModel)

    fun requestActiveModelLoad() = engine.loadIfNeeded(settings().activeModel, engine.models())
}

private val HUGGING_FACE_MODEL = Regex("[A-Za-z0-9._-]{1,100}/[A-Za-z0-9._-]{1,150}(?::[A-Za-z0-9._-]{1,40})?")
private val RUNNING_MODEL_STATES = setOf("loading", "loaded", "sleeping", "downloading")
