package com.venusta.server.database

import com.venusta.server.security.sha256
import java.sql.Connection

/** Every update step of the database, in order. A released step never changes; a change to the tables is a new step. */
internal val MIGRATIONS = listOf("001_initial_schema.sql", "002_account_trash_and_deletion.sql", "003_group_guests.sql")

/** Applies the missing steps. It stops when an applied step differs from the one in this server. */
internal fun Connection.migrate() {
    execute("CREATE TABLE IF NOT EXISTS schema_migrations(version INTEGER PRIMARY KEY, checksum TEXT NOT NULL, applied_at TIMESTAMPTZ NOT NULL DEFAULT now())")
    MIGRATIONS.forEachIndexed { index, file ->
        val version = index + 1
        val sql = migrationText(file)
        val checksum = sha256(sql)
        val applied = first("SELECT checksum FROM schema_migrations WHERE version=?", version) { it.getString(1) }
        if (applied != null) {
            check(applied == checksum) { "Database migration $version checksum does not match the applied version" }
        } else {
            sql.split(Regex(";\\s*(?:\\r?\\n|$)")).map(String::trim).filter(String::isNotBlank)
                .forEach { statement -> createStatement().use { it.execute(statement) } }
            execute("INSERT INTO schema_migrations(version,checksum) VALUES (?,?)", version, checksum)
        }
    }
}

private fun migrationText(file: String): String =
    requireNotNull(Database::class.java.classLoader.getResourceAsStream("db/migration/$file")) { "Database migration resource is missing: $file" }
        .bufferedReader().use { it.readText() }
