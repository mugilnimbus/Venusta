package com.venusta.app.assistant

import com.venusta.app.ai.RemoteInferenceStatus

internal const val SERVER_PREPARING_LABEL = AssistantStage.LOADING

internal const val SERVER_STILL_PREPARING = "Your server is still loading its model. Try again in a minute, or tap **Your server** above and switch to **This phone**."

internal const val SERVER_LOAD_FAILED = "Your server could not load its model. Often another program is using its graphics memory. Tap **Your server** above and switch to **This phone**, or free the memory and try again."

/**
 * Asks the server until its model is ready, calling [onWaiting] once when it is not, for up to [limitMs].
 * Fails with [SERVER_STILL_PREPARING] if the model is still not ready then, and with [SERVER_LOAD_FAILED] as soon as
 * loading fails. A failure in the first answer is from an earlier try: asking has just started a new one.
 */
internal suspend fun waitForServerModel(
    check: suspend () -> RemoteInferenceStatus,
    limitMs: Long = 120_000,
    stepMs: Long = 2_000,
    pause: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
    onWaiting: () -> Unit
): RemoteInferenceStatus {
    var waited = 0L
    var told = false
    while (true) {
        val status = check()
        if (status.ready) return status
        if (status.loadFailed && told) error(SERVER_LOAD_FAILED)
        if (waited >= limitMs) error(SERVER_STILL_PREPARING)
        if (!told) { onWaiting(); told = true }
        pause(stepMs)
        waited += stepMs
    }
}

/** The status line under the chat while the assistant works: what the model is doing now. */
internal object AssistantStage {
    const val LOADING = "Loading the model"
    const val THINKING = "Thinking"
    const val WRITING = "Writing"

    fun forTool(name: String): String = when {
        name == "find_activity" -> "Searching your entries"
        name == "get_details" -> "Checking your records"
        name == "show_chart" -> "Drawing the chart"
        name == "edit_entry" || name == "delete_entry" -> "Preparing the change"
        name == "set_budget" -> "Setting the budget"
        name == "change_setting" -> "Changing the setting"
        name.startsWith("add_") || name.startsWith("propose_") -> "Preparing the entry"
        else -> "Checking your records"
    }
}
