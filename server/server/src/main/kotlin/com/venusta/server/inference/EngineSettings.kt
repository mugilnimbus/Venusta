package com.venusta.server.inference

import kotlinx.serialization.Serializable

@Serializable
internal data class EngineSettings(
    /** Gemma 4 E4B: the best measured quality for its speed with thinking off (bench/results/1.0.0.md). */
    val activeModel: String = "google/gemma-4-E4B-it-qat-q4_0-gguf:Q4_0",
    val contextTokens: Int = 16_384,
    /** The answer's limit. With thinking on, [thinkingTokens] come on top. */
    val maxOutputTokens: Int = 384,
    /** Thinking on: 90 of 92 eval turns against 81 of 92 with it off (bench/results/1.0.0-server.md). */
    val reasoningEffort: String = "auto",
    /** The most tokens the model may think before each answer. Earlier thinking is not sent again. */
    val thinkingTokens: Int = 2_048,
    val temperature: Double = 0.0,
    val topP: Double = 1.0,
    val topK: Int = 1,
    val seed: Int = 0,
    val parallelSlots: Int = 1,
    val threads: Int = 6,
    val batchThreads: Int = 6,
    val batchSize: Int = 2_048,
    val microBatchSize: Int = 512,
    val gpuLayers: String = "all",
    val splitMode: String = "layer",
    val tensorSplit: String = "",
    val mainGpu: Int = 0,
    val fitToMemory: Boolean = true,
    val fitTargetMiB: Int = 1_024,
    val flashAttention: String = "auto",
    val cacheTypeK: String = "f16",
    val cacheTypeV: String = "f16",
    /** Seconds without a request before the server stops the model worker, which frees all its GPU memory; 0 keeps it loaded. */
    val idleUnloadSeconds: Int = 120
) {
    /** Tokens kept free for thinking: none when thinking is off. */
    val thinkingReserve: Int get() = if (reasoningEffort == "none") 0 else thinkingTokens

    /** What is left for the prompt and the chat. */
    val promptTokens: Int get() = contextTokens - maxOutputTokens - thinkingReserve
}

/** These settings, trimmed, or an explanation of the first value that the engine cannot use. */
internal fun EngineSettings.validated(): EngineSettings {
    require(activeModel.isNotBlank() && activeModel.length <= 256) { "Choose an active model" }
    require(contextTokens in 512..32_768) { "Context must be between 512 and 32768 tokens" }
    require(maxOutputTokens in 64..4_096) { "The answer limit must be 64-4096 tokens" }
    require(thinkingTokens in 128..8_192) { "The thinking budget must be 128-8192 tokens" }
    val reserve = maxOutputTokens + thinkingReserve
    // Keep at least a quarter of the context for the system prompt and the chat.
    require(reserve <= contextTokens * 3 / 4) {
        "The answer limit and thinking budget must leave a quarter of the context for the chat"
    }
    require(reasoningEffort in setOf("none", "auto")) { "Choose a valid reasoning mode" }
    require(temperature in 0.0..2.0 && topP in 0.01..1.0 && topK in 1..128) {
        "Sampling controls are outside the supported range"
    }
    require(parallelSlots in 1..8) { "Parallel slots must be 1-8" }
    require(threads in 1..64 && batchThreads in 1..64) { "Thread counts must be 1-64" }
    require(batchSize in 128..8_192 && microBatchSize in 64..batchSize) { "Batch sizes are invalid" }
    require(gpuLayers == "all" || gpuLayers == "auto" || gpuLayers.toIntOrNull()?.let { it in 0..999 } == true) {
        "GPU layers must be all, auto, or 0-999"
    }
    require(splitMode in setOf("none", "layer", "row", "tensor")) { "Choose a valid split mode" }
    require(tensorSplit.isBlank() || TENSOR_SPLIT.matches(tensorSplit)) { "Tensor split must be comma-separated positive numbers" }
    require(mainGpu in 0..15) { "Main GPU index must be 0-15" }
    require(fitTargetMiB in 128..16_384) { "Fit target must be 128-16384 MiB" }
    require(flashAttention in setOf("on", "off", "auto")) { "Choose a valid Flash Attention mode" }
    require(cacheTypeK in CACHE_TYPES && cacheTypeV in CACHE_TYPES) { "Choose a supported KV cache type" }
    require(idleUnloadSeconds == 0 || idleUnloadSeconds in 30..86_400) { "Idle unload must be 0 (never) or 30-86400 seconds" }
    return copy(
        activeModel = activeModel.trim(),
        reasoningEffort = reasoningEffort.trim().lowercase(),
        tensorSplit = tensorSplit.trim()
    )
}

private val TENSOR_SPLIT = Regex("[0-9]+(?:\\.[0-9]+)?(?:,[0-9]+(?:\\.[0-9]+)?)*")
private val CACHE_TYPES = setOf("f32", "f16", "bf16", "q8_0", "q4_0", "q4_1", "iq4_nl", "q5_0", "q5_1")
