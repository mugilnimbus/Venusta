package com.venusta.server.monitoring

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BackupStatusTest {
    @Test fun `a missing or old backup is an alert and a recent one is not`() {
        val dir = Files.createTempDirectory("backups")
        assertFalse(backupStatus(dir, 86_400, 1_000_000).ok)
        Files.writeString(dir.resolve(".last-success-epoch"), "1000000\n")
        assertTrue(backupStatus(dir, 86_400, 1_000_000 + 86_400).ok)
        val late = backupStatus(dir, 86_400, 1_000_000 + 2 * 86_400 + 3_601)
        assertFalse(late.ok)
        assertEquals(2 * 86_400L + 3_601, late.ageSeconds)
    }
}
