package com.venusta.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.venusta.app.data.AssistantLocalStore
import com.venusta.app.data.FinanceRepository
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class FinanceAssistantEndToEndDeviceTest {
    private data class TurnResult(val toolNames: List<String>, val finalText: String, val usedFinanceData: Boolean)

    @Test
    fun retainedRuntimeReturnsToolDataToGemmaForNaturalFinalAnswer() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = FinanceRepository.get(context)
        val tools = FinanceAssistantTools(repository)
        val store = AssistantLocalStore(context)
        val conversationId = UUID.randomUUID().toString()
        store.openConversation(conversationId, "Read-only device acceptance", System.currentTimeMillis())
        val runtime = AiRuntimeClient(context)
        val session = runtime.openOrSkip(nativeConfig("Venusta read-only acceptance", conversationId))
        try {
            val state = repository.state.value
            val today = LocalDate.now()
            val status = runTurn(session, tools, conversationId, state, "What is my current financial status?")
            assertTrue(status.toolNames.contains("current_financial_status"))
            assertTrue(status.usedFinanceData)
            assertTrue(status.finalText.isNotBlank())

            val yesterday = today.minusDays(1)
            val activity = runTurn(session, tools, conversationId, state, "How much cash went out yesterday, $yesterday?")
            assertTrue(activity.toolNames.contains("query_activity"))
            assertTrue(activity.usedFinanceData)
            assertTrue(activity.finalText.isNotBlank())

            val settings = runTurn(session, tools, conversationId, state, "Change Settings currency to USD.")
            assertFalse(settings.toolNames.any { it.contains("setting", true) && it in FinanceAssistantTools.TOOL_NAMES })
        } finally {
            session.close()
            store.closeAndClear(conversationId, System.currentTimeMillis())
        }
        assertTrue(runCatching { session.sendUserMessage("This must fail after close") }.isFailure)
    }

    @Test
    fun cashQuestionFromScreenshotUsesFinanceInsteadOfClaimingNoAccess() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = FinanceRepository.get(context)
        val tools = FinanceAssistantTools(repository)
        val conversationId = UUID.randomUUID().toString()
        val runtime = AiRuntimeClient(context)
        val session = runtime.openOrSkip(nativeConfig("Venusta screenshot regression", conversationId))
        try {
            val expectedAvailable = JSONObject(
                tools.execute(conversationId, "current_financial_status", JSONObject()).resultJson
            ).getJSONObject("data").getString("overallAvailable").substringAfter(' ')
            val result = runTurn(
                session, tools, conversationId, repository.state.value,
                "How much cash do have.? i"
            )
            assertTrue("Cash question used ${result.toolNames}: ${result.finalText}",
                result.toolNames.contains("current_financial_status"))
            assertTrue(result.usedFinanceData)
            assertFalse(result.finalText.contains("don't have access", ignoreCase = true))
            assertTrue("Expected Finance-formatted $expectedAvailable in: ${result.finalText}",
                result.finalText.contains(expectedAvailable))
        } finally {
            session.close()
        }
    }

    @Test
    fun retainedRuntimeActuallyProvidesPreviousUserAndModelTurns() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val conversationId = UUID.randomUUID().toString()
        val runtime = AiRuntimeClient(context)
        val session = runtime.openOrSkip(nativeConfig("Venusta retained context probe", conversationId))
        try {
            val first = AssistantDirectiveParser.parse(session.sendUserMessage(
                "{\"session_context\":{\"today\":\"2026-08-26\"},\"user_message\":\"Remember the codeword ORANGE and reply briefly.\"}"
            ))
            assertFalse(first is AssistantModelDirective.ToolCall)
            val second = AssistantDirectiveParser.parse(session.sendUserMessage(
                "{\"session_context\":{\"today\":\"2026-08-26\"},\"user_message\":\"What codeword did I give you?\"}"
            ))
            val answer = (second as? AssistantModelDirective.Final)?.message ?: (second as? AssistantModelDirective.Clarification)?.message.orEmpty()
            assertTrue("Retained response was: $answer", answer.contains("ORANGE", ignoreCase = true))
        } finally {
            session.close()
        }
    }

    @Test
    fun invalidToolResultExplainsMistakeAndCanBeRetriedInSameSession() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = FinanceRepository.get(context)
        val tools = FinanceAssistantTools(repository)

        val unknown = JSONObject(tools.execute("session", "period_summary", JSONObject()).resultJson)
        assertTrue(unknown.getBoolean("retryable"))
        assertTrue(unknown.getJSONObject("error").getString("mistake").contains("period_summary"))
        assertTrue(unknown.getJSONObject("error").getString("correction").contains("query_activity"))

        val badDate = JSONObject(tools.execute(
            "session", "query_activity", JSONObject().put("start", "yesterday").put("endInclusive", "today")
        ).resultJson)
        assertTrue(badDate.getJSONObject("error").getString("correction").contains("YYYY-MM-DD"))
    }

    private suspend fun runTurn(
        session: AiInferenceSession,
        tools: FinanceAssistantTools,
        conversationId: String,
        state: com.venusta.app.data.FinanceState,
        userMessage: String
    ): TurnResult {
        val request = JSONObject()
            .put("session_context", JSONObject(FinanceAssistantTools.contextJson(state, "DEVICE_TEST", LocalDate.now(), 0)))
            .put("user_message", userMessage)
            .toString()
        var raw = session.sendUserMessage(request)
        val names = mutableListOf<String>()
        var usedFinance = false
        var awaitingCorrection = false
        var auditedUngroundedFinal = false
        val transcript = mutableListOf<String>()
        repeat(8) {
            transcript += raw.take(600)
            val parsed = runCatching { AssistantDirectiveParser.parse(raw) }
            if (parsed.isFailure) {
                raw = session.sendUserMessage(directiveRepairRequest(parsed.exceptionOrNull()))
                return@repeat
            }
            when (val directive = parsed.getOrThrow()) {
                is AssistantModelDirective.ToolCall -> {
                    names += directive.name
                    val result = tools.execute(conversationId, directive.name, directive.arguments)
                    val resultObject = JSONObject(result.resultJson)
                    transcript += "tool_result(${directive.name},${result.resultJson.length}):${result.resultJson.take(600)}"
                    if (resultObject.optString("status") == "OK") {
                        usedFinance = true
                        awaitingCorrection = false
                    } else awaitingCorrection = resultObject.optBoolean("retryable", false)
                    raw = session.sendToolResultDetailed(directive.id, compactAssistantToolResult(result.resultJson)).text
                }
                is AssistantModelDirective.Clarification -> return TurnResult(names, directive.message, usedFinance)
                is AssistantModelDirective.Final -> {
                    if (awaitingCorrection) {
                        raw = session.sendUserMessage(
                            "{\"protocol_error\":\"The previous tool call failed.\",\"instruction\":\"Use the supplied correction and send a corrected tool_call before answering.\"}"
                        )
                        return@repeat
                    }
                    if (!usedFinance && !auditedUngroundedFinal) {
                        auditedUngroundedFinal = true
                        raw = session.sendUserMessage(ungroundedFinalAuditRequest(userMessage))
                        return@repeat
                    }
                    return TurnResult(names, directive.message, usedFinance)
                }
            }
        }
        error("Local model exceeded the bounded read-only tool loop: ${transcript.joinToString(" | ")}")
    }
}

/** The app's phone chat (ADR 0013): native tools, the core tool set, the default prompt. */
private fun nativeConfig(clientName: String, sessionId: String): AiRuntimeSessionConfig =
    assistantNativeSessionConfig(
        AiRuntimeSessionConfig(clientName = clientName, systemPrompt = "", sessionId = sessionId),
        FinanceAssistantSettings(), overview = null, toolSet = AssistantToolSet.CORE
    )

/**
 * Issue #11: a phone without Nimbus AI, its model, or access for this app skips these tests, with the reason,
 * instead of failing. Access needs the app's own screen once (ADR 0013), so allow Venusta in Nimbus AI first.
 */
private suspend fun AiRuntimeClient.openOrSkip(config: AiRuntimeSessionConfig): AiInferenceSession {
    assumeTrue("Nimbus AI must be installed for this device test", isInstalled())
    return try {
        openSession(config)
    } catch (error: Exception) {
        assumeTrue("Nimbus AI could not open a model session (is the model downloaded?): ${error.message}", false)
        throw error
    }
}
