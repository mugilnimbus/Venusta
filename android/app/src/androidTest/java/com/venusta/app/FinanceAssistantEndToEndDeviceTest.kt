package com.venusta.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.venusta.app.ai.AiInferenceSession
import com.venusta.app.ai.AiRuntimeClient
import com.venusta.app.ai.AiRuntimeSessionConfig
import com.venusta.app.assistant.AssistantDirectiveParser
import com.venusta.app.assistant.AssistantEntryKind
import com.venusta.app.assistant.AssistantModelDirective
import com.venusta.app.assistant.AssistantPrompt
import com.venusta.app.assistant.AssistantToolSet
import com.venusta.app.assistant.AssistantTurnOutcome
import com.venusta.app.assistant.AssistantTurnRunner
import com.venusta.app.assistant.FinanceAssistantSettings
import com.venusta.app.assistant.FinanceAssistantTools
import com.venusta.app.assistant.assistantSessionConfig
import com.venusta.app.assistant.assistantTurnRequest
import com.venusta.app.data.DEFAULT_BANK_ACCOUNT_ID
import com.venusta.app.data.FinanceState
import com.venusta.app.data.FinancialAccount
import com.venusta.app.data.FinancialAccountType
import com.venusta.app.data.Transaction
import com.venusta.app.data.TransactionType
import com.venusta.app.data.accountName
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** The app's own turn runner with the real model on this phone. The ledger is made up, so the phone's records do not matter. */
@RunWith(AndroidJUnit4::class)
class FinanceAssistantEndToEndDeviceTest {
    private val today = LocalDate.now()
    private val ledger = FinanceState(
        financialAccounts = listOf(FinancialAccount(DEFAULT_BANK_ACCOUNT_ID, "Bank", FinancialAccountType.BANK)),
        transactions = listOf(
            Transaction("salary", 200_000, TransactionType.INCOME, "Salary", DEFAULT_BANK_ACCOUNT_ID, today.toEpochDay()),
            Transaction("lunch", 1_234, TransactionType.EXPENSE, "Eating out", DEFAULT_BANK_ACCOUNT_ID, today.toEpochDay(), "Lunch")
        )
    )

    private fun ask(question: String): AssistantTurnOutcome = runBlocking {
        val overview = AssistantPrompt.ledgerOverview(ledger, today)
        val session = AiRuntimeClient(InstrumentationRegistry.getInstrumentation().targetContext)
            .openOrSkip(nativeConfig("Venusta device test", UUID.randomUUID().toString(), overview))
        try {
            AssistantTurnRunner(FinanceAssistantTools({ ledger }, { today }), 6, 4_000, AssistantToolSet.CORE)
                .run(session, assistantTurnRequest(ledger, "HOME", today, 0, null, question), question, "device-test", knownFacts = overview)
        } finally {
            session.close()
        }
    }

    @Test
    fun aBalanceQuestionIsAnsweredFromTheLedger() {
        // A small model sometimes asks back instead of answering, so it gets one more try. How often is the answer test's job.
        val question = "How much money is in my bank account?"
        val outcome = ask(question).let { if (it is AssistantTurnOutcome.Clarification) ask(question) else it }
        assertTrue(outcome.toString(), outcome is AssistantTurnOutcome.Answer && outcome.text.replace(",", "").contains("1987.66"))
    }

    @Test
    fun anExpenseBecomesACardThatIsNotSaved() {
        val cards = (ask("Spent 48 from bank on concert tickets") as AssistantTurnOutcome.Entries).drafts
        assertEquals(listOf(AssistantEntryKind.EXPENSE to 4_800L), cards.map { it.kind to it.amountMinor })
        assertEquals("Bank", cards.single().accountName)
    }

    @Test
    fun theModelRemembersTheEarlierMessages() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val conversationId = UUID.randomUUID().toString()
        val runtime = AiRuntimeClient(context)
        val session = runtime.openOrSkip(nativeConfig("Venusta retained context probe", conversationId))
        try {
            val first = AssistantDirectiveParser.parse(session.sendUserMessageDetailed(
                "{\"session_context\":{\"today\":\"2026-08-26\"},\"user_message\":\"Remember the codeword ORANGE and reply briefly.\"}"
            ).text)
            assertFalse(first is AssistantModelDirective.ToolCall)
            val second = AssistantDirectiveParser.parse(session.sendUserMessageDetailed(
                "{\"session_context\":{\"today\":\"2026-08-26\"},\"user_message\":\"What codeword did I give you?\"}"
            ).text)
            val answer = (second as? AssistantModelDirective.Final)?.message ?: (second as? AssistantModelDirective.Clarification)?.message.orEmpty()
            assertTrue("Retained response was: $answer", answer.contains("ORANGE", ignoreCase = true))
        } finally {
            session.close()
        }
    }

    @Test
    fun anAnswerThatStopsAtItsLimitIsMarkedAndTheChatGoesOn() = runBlocking {
        val session = AiRuntimeClient(InstrumentationRegistry.getInstrumentation().targetContext)
            .openOrSkip(nativeConfig("Venusta limit test", UUID.randomUUID().toString()).copy(maxOutputTokens = 32))
        try {
            assertTrue("a long answer", session.sendUserMessageDetailed("Write one hundred words about why people save money.").cutOff)
            val next = session.sendUserMessageDetailed("Now answer with only the word: done")
            assertFalse(next.toString(), next.cutOff)
            assertTrue(next.text, next.text.contains("done", ignoreCase = true))
        } finally {
            session.close()
        }
    }
}

/** The app's phone chat (ADR 0016): native tools, the core tool set, the default prompt. */
private fun nativeConfig(clientName: String, sessionId: String, overview: String? = null): AiRuntimeSessionConfig =
    assistantSessionConfig(
        AiRuntimeSessionConfig(clientName = clientName, systemPrompt = "", sessionId = sessionId),
        FinanceAssistantSettings(), overview = overview, toolSet = AssistantToolSet.CORE
    )

/**
 * Issue #11: a phone without Nimbus AI, its model, or access for this app skips these tests, with the reason,
 * instead of failing. Access needs the app's own screen once (ADR 0016), so allow Venusta in Nimbus AI first.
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
