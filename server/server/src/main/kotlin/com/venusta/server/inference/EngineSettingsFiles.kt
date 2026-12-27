package com.venusta.server.inference

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Where the settings live: a JSON file for this server and a start file that the engine container reads. */
internal class EngineSettingsFiles(private val configDirectory: Path, private val modelsDirectory: Path) {
    fun load(): EngineSettings = runCatching {
        settingsJson.decodeFromString<EngineSettings>(Files.readString(configDirectory.resolve("runtime-settings.json")))
    }.getOrDefault(EngineSettings()).validated()

    fun save(settings: EngineSettings) {
        Files.createDirectories(configDirectory)
        write("runtime-settings.json", settingsJson.encodeToString(settings))
        write("models.ini", enginePreset(settings, localModels()))
    }

    /** The engine never sees a half-written file. */
    private fun write(name: String, text: String) {
        val target = configDirectory.resolve(name)
        val temporary = configDirectory.resolve("$name.tmp")
        Files.writeString(temporary, text)
        runCatching { Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING) }
            .getOrElse { Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING) }
    }

    private fun localModels(): List<Pair<String, String>> = if (!Files.isDirectory(modelsDirectory)) emptyList() else
        Files.list(modelsDirectory).use { paths ->
            paths.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".gguf", ignoreCase = true) }
                .map { path ->
                    val fileName = path.fileName.toString()
                    modelId(fileName.substringBeforeLast('.')) to fileName
                }
                .sorted(compareBy<Pair<String, String>> { it.first })
                .toList()
        }
}

private fun modelId(fileName: String): String = fileName.lowercase()
    .replace(Regex("[^a-z0-9._-]+"), "-")
    .trim('-')
    .take(128)
    .ifBlank { "local-model" }

/** The engine's start file: the shared settings, then one section per [models] entry (its ID and file name). */
internal fun enginePreset(settings: EngineSettings, models: List<Pair<String, String>>): String = buildString {
    appendLine("version = 1")
    appendLine()
    appendLine("[*]")
    appendLine("ctx-size = ${settings.contextTokens}")
    appendLine("parallel = ${settings.parallelSlots}")
    appendLine("threads = ${settings.threads}")
    appendLine("threads-batch = ${settings.batchThreads}")
    appendLine("batch-size = ${settings.batchSize}")
    appendLine("ubatch-size = ${settings.microBatchSize}")
    appendLine("n-gpu-layers = ${settings.gpuLayers}")
    appendLine("split-mode = ${settings.splitMode}")
    if (settings.tensorSplit.isNotBlank()) appendLine("tensor-split = ${settings.tensorSplit}")
    appendLine("main-gpu = ${settings.mainGpu}")
    appendLine("fit = ${if (settings.fitToMemory) "on" else "off"}")
    appendLine("fit-target = ${settings.fitTargetMiB}")
    appendLine("flash-attn = ${settings.flashAttention}")
    appendLine("cache-type-k = ${settings.cacheTypeK}")
    appendLine("cache-type-v = ${settings.cacheTypeV}")
    appendLine("cont-batching = on")
    appendLine("metrics = on")
    appendLine("webui = off")
    // Sleep keeps the worker and its GPU context. The server stops the worker instead (EngineClient.unloadIdle).
    appendLine("sleep-idle-seconds = -1")
    appendLine()
    models.forEach { (id, fileName) ->
        appendLine("[$id]")
        appendLine("model = /models/$fileName")
        appendLine("load-on-startup = ${id == settings.activeModel}")
        appendLine()
    }
}

private val settingsJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    prettyPrint = true
}
