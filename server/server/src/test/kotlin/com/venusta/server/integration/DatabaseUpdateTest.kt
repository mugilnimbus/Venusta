package com.venusta.server.integration

import com.venusta.server.database.Database
import com.venusta.server.security.Passwords
import com.venusta.server.security.sha256
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

/** A server starts on the database of an older version. */
internal class DatabaseUpdateTest : RealServer() {
    @Test fun `an update keeps the accounts of the first database version`() {
        val url = newDatabase()
        val user = UUID.randomUUID()
        connect(url).use { old ->
            val first = migration("001_initial_schema.sql")
            old.sql("CREATE TABLE schema_migrations(version INTEGER PRIMARY KEY, checksum TEXT NOT NULL, applied_at TIMESTAMPTZ NOT NULL DEFAULT now())")
            first.split(Regex(";\\s*(?:\\r?\\n|$)")).map(String::trim).filter(String::isNotBlank).forEach { old.sql(it) }
            old.sql("INSERT INTO schema_migrations(version,checksum) VALUES (1,'${sha256(first)}')")
            old.sql("INSERT INTO users(id,username,display_name,password_hash) VALUES ('$user','asha','Asha','${Passwords.hash(PASSWORD)}')")
        }
        // The second start finds an updated database and must change nothing.
        repeat(2) { server(url) { client -> assertEquals(user.toString(), client.login("asha").user.id) } }
    }

    @Test fun `a server refuses a database whose update steps differ`() {
        val url = newDatabase()
        Database(config(url)).close()
        connect(url).use { it.sql("UPDATE schema_migrations SET checksum='changed' WHERE version=2") }
        assertFailsWith<IllegalStateException> { Database(config(url)) }
    }

    private fun migration(name: String) = assertNotNull(javaClass.classLoader.getResource("db/migration/$name")).readText()
}
