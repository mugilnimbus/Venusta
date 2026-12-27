package com.venusta.app.integration

import com.venusta.app.data.FinanceRepository
import com.venusta.app.data.FinanceState
import com.venusta.app.data.SyncOperation
import com.venusta.app.data.SyncPushRequest
import java.io.File
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A ledger with one record of every kind, as the phone uploads it, equals docs/protocol/ledger_upload.json.
 * The server test SyncFlowTest sends that same file to a real server, so the two sides cannot drift apart.
 * After an intended change, write the file again: VENUSTA_WRITE_FIXTURES=1 ./gradlew :app:testDebugUnitTest --tests '*LedgerUploadTest*'
 */
class LedgerUploadTest {
    /** The phone gives each change a random ID and time; the file needs the same ones every time. */
    private val upload = SyncPushRequest(FinanceRepository.allEntityOperations(LedgerWithEverything.ledger).map {
        SyncOperation(FinanceRepository.stableId("fixture:operation:${it.entityType}:${it.entityId}"), it.entityType, it.entityId, it.action, it.scopeType, it.scopeId, it.baseVersion, it.payloadJson?.let(Json::parseToJsonElement))
    })

    @Test fun `the upload equals the shared file`() {
        val json = Json { encodeDefaults = true; prettyPrint = true; prettyPrintIndent = "  " }
        val file = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "docs/protocol") }.first { it.isDirectory }.resolve("ledger_upload.json")
        if (System.getenv("VENUSTA_WRITE_FIXTURES") != null) file.writeText(json.encodeToString(SyncPushRequest.serializer(), upload) + "\n")
        val shared = json.decodeFromString(SyncPushRequest.serializer(), file.readText())
        assertEquals(shared.operations.map { it.entityType to it.entityId }, upload.operations.map { it.entityType to it.entityId })
        shared.operations.zip(upload.operations).forEach { (expected, actual) -> assertEquals("${expected.entityType} changed", expected, actual) }
    }

    @Test fun `every kind of record is in the upload`() {
        val lists = FinanceState::class.java.declaredFields.filter { List::class.java.isAssignableFrom(it.type) && !java.lang.reflect.Modifier.isStatic(it.modifiers) }
        lists.forEach { it.isAccessible = true; assertTrue("Add a record to ${it.name} in LedgerWithEverything", (it.get(LedgerWithEverything.ledger) as List<*>).isNotEmpty()) }
        // Every list is one kind; the profile, group expenses and settlements come on top.
        assertEquals(lists.size + 3, upload.operations.map { it.entityType }.distinct().size)
    }
}
