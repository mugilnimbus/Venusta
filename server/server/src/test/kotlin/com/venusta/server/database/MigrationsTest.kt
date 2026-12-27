package com.venusta.server.database

import com.venusta.server.security.sha256
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A server stores the checksum of each update step and stops when a step differs. An edited file would therefore
 * keep every installed server from starting. To change the database, add a new file and a new line here.
 */
class MigrationsTest {
    private val released = mapOf(
        "001_initial_schema.sql" to "d71b750008fa96c2e9f837144c46ea91cffe321793d183819c0b14d2198ec178",
        "002_account_trash_and_deletion.sql" to "9b8e47e85d52aca0826f336688dce86c99a3f21788874e8620b2950656fb38a0",
        "003_group_guests.sql" to "b8db1c6412269508677f22a7284767a5f2bb6c26f25afd337f29ef40a4f6e37a"
    )

    @Test fun `every update step of the server is listed here`() = assertEquals(MIGRATIONS.toSet(), released.keys)

    @Test fun `released update steps never change`() {
        released.forEach { (name, checksum) ->
            assertEquals(checksum, sha256(javaClass.classLoader.getResource("db/migration/$name")!!.readText()), name)
        }
    }
}
