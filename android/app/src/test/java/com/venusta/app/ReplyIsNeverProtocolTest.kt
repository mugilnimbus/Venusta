package com.venusta.app

import android.net.Uri
import com.venusta.app.eval.EvalLedger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Whatever shape a model gives its tool request, the user sees words, never the request itself. */
class ReplyIsNeverProtocolTest {
    private val call = """{"type":"tool_call","id":"1","name":"find_activity","arguments":{"kind":"spending","period":"THIS_MONTH"}}"""
    private val shapes = mapOf(
        "plain" to call,
        "in a code block" to "```json\n$call\n```",
        "in a code block without a language" to "```\n$call\n```",
        "after words" to "Let me look that up.\n$call",
        "before words" to "$call\nI will check.",
        "in tags" to "<tool_call>$call</tool_call>",
        "wrapped" to """{"tool_call":{"id":"1","name":"find_activity","arguments":{"period":"THIS_MONTH"}}}""",
        "with the tool as the type" to """{"type":"find_activity","arguments":{"period":"THIS_MONTH"}}""",
        "cut off" to call.dropLast(20),
        "twice" to "$call\n$call",
        "after thinking" to "<think>I need the spending.</think>$call",
        "an unknown tool" to """{"type":"tool_call","id":"1","name":"look_around","arguments":{}}"""
    )

    private class Session(replies: List<String>) : AiInferenceSession {
        private val replies = ArrayDeque(replies)
        override val sessionId = "test"
        private fun next() = AiInferenceResponse(nativeTextDirective(replies.removeFirstOrNull() ?: "Here is your spending."), AiInferenceUsage("m", "m", "Test", 0, 0, 0, 0, 0))
        override suspend fun sendUserMessageDetailed(prompt: String, attachmentUri: Uri?, onDelta: (String) -> Unit) = next()
        override suspend fun sendToolResultDetailed(toolCallId: String, resultJson: String, onDelta: (String) -> Unit) = next()
        override suspend fun close() = Unit
    }

    private fun shownText(vararg replies: String): String = runBlocking {
        val runner = AssistantTurnRunner(FinanceAssistantTools({ EvalLedger.state }, { EvalLedger.today }), 6, 4_000, AssistantToolSet.CORE)
        when (val outcome = runCatching { runner.run(Session(replies.toList()), "{}", "How much did I spend?", "c") }.getOrNull()) {
            is AssistantTurnOutcome.Answer -> outcome.text
            is AssistantTurnOutcome.Clarification -> outcome.text
            else -> ""
        }
    }

    private fun assertWords(shape: String, text: String) =
        listOf("\"type\"", "tool_call", "\"arguments\"", "```").forEach { assertFalse("$shape: the user would see $text", it in text) }

    @Test
    fun aToolRequestInAnyShapeIsNotShown() = shapes.forEach { (shape, reply) -> assertWords(shape, shownText(reply)) }

    @Test
    fun aModelThatRepeatsTheRequestIsNotShownEither() = shapes.forEach { (shape, reply) -> assertWords(shape, shownText(*Array(8) { reply })) }

    @Test
    fun anOrdinaryAnswerIsShownAsItIs() {
        listOf("You spent nothing {yet}.", "Use **Settings** to change it.", "- Food\n- Rent").forEach { answer ->
            assertTrue(answer, shownText(answer, answer) == answer)
        }
    }
}
