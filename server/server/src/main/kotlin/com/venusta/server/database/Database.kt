package com.venusta.server.database

import com.venusta.server.ServerConfig
import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import java.sql.Connection

/** The connection pool of the server's PostgreSQL. It brings the tables up to date when it opens. */
internal class Database(config: ServerConfig) : AutoCloseable {
    private val dataSource = HikariDataSource(HikariConfig().apply {
        jdbcUrl = config.jdbcUrl
        username = config.dbUser
        password = config.dbPassword
        maximumPoolSize = 8
        minimumIdle = 1
        connectionTimeout = 10_000
    })

    init { transaction(Connection::migrate) }

    fun ready(): Boolean = runCatching { query { it.isValid(2) } }.getOrDefault(false)

    fun <T> query(block: (Connection) -> T): T = dataSource.connection.use(block)

    /** All of [block] is saved, or nothing when it fails. */
    fun <T> transaction(block: (Connection) -> T): T = query { connection ->
        connection.autoCommit = false
        try { block(connection).also { connection.commit() } } catch (error: Throwable) { connection.rollback(); throw error }
    }

    override fun close() = dataSource.close()
}
