package com.venusta.app.assistant

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantTurnChecksTest {
    @Test fun `a number inside another number is not a match`() {
        assertFalse(numbersAreGrounded("You spent 60 EUR.", """{"total":"160.00 EUR"}"""))
        assertTrue(numbersAreGrounded("You spent 12 EUR on 5 Dec.", """{"total":"12.00 EUR","date":"2026-12-05"}"""))
        assertTrue(statesUnknownMoney("That is $60.", "160.00"))
        assertFalse(statesUnknownMoney("You have 3 loans since 2026.", ""))
    }

    @Test fun `malformed directives receive bounded same-session repair guidance`() {
        val request = directiveRepairRequest(IllegalArgumentException("Incomplete JSON"))

        assertTrue(request.contains("protocol_error"))
        assertTrue(request.contains("Retry the same request"))
        assertTrue(request.length < 400)
    }

    @Test fun `finance label requires every number to come from tool results`() {
        val results = """{"status":"OK","data":{"overallAvailable":"INR 123456.00","dueOccurrenceCount":2}}"""
        assertTrue(numbersAreGrounded("You have INR 1,23,456.00 available and 2 payments due.", results))
        assertTrue(numbersAreGrounded("No amounts here.", results))
        assertFalse(numbersAreGrounded("You have INR 1,25,000.00 available.", results))
    }
}
