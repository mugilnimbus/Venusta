package com.venusta.server.groups

import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

class DeletedMembersTest {
    private val asha = UUID.fromString("00000000-0000-0000-0000-00000000000a")
    private val ben = UUID.fromString("00000000-0000-0000-0000-00000000000b")
    private fun json(text: String) = Json.parseToJsonElement(text)

    @Test fun `a group expense loses the name of the deleted member and keeps every amount`() {
        val expense = json("""{"id":"e1","title":"Dinner","amountMinor":3000,"paidBy":"Ben","participants":["Asha","Ben"],"epochDay":20800,"paidByUserId":"$ben","participantUserIds":["$asha","$ben"]}""")
        val kept = anonymizeSharedPayload("GROUP_EXPENSE", expense, ben, "Ben").jsonObject
        assertEquals(JsonPrimitive(3000), kept["amountMinor"])
        assertEquals(JsonPrimitive("Dinner"), kept["title"])
        assertEquals(JsonPrimitive(deletedMemberLabel(ben)), kept["paidBy"])
        assertFalse("\"Ben\"" in kept.toString())
        assertTrue("Asha" in kept.toString())
    }

    @Test fun `an entry without the deleted member stays the same`() {
        val expense = json("""{"id":"e1","title":"Taxi","amountMinor":900,"paidBy":"Asha","participants":["Asha"],"epochDay":20800,"paidByUserId":"$asha","participantUserIds":["$asha"]}""")
        assertEquals(expense, anonymizeSharedPayload("GROUP_EXPENSE", expense, ben, "Ben"))
    }

    @Test fun `two deleted members keep different labels`() {
        val other = UUID.fromString("10000000-0000-0000-0000-00000000000b")
        assertTrue(deletedMemberLabel(ben) != deletedMemberLabel(other))
    }
}
