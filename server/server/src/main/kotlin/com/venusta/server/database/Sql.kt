package com.venusta.server.database

import com.venusta.server.sync.read
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.util.UUID

/** Runs one change and returns the number of rows it touched. */
internal fun Connection.execute(sql: String, vararg values: Any?): Int = prepareStatement(sql).use { it.bind(values); it.executeUpdate() }

/** Every row of one query. */
internal fun <T> Connection.list(sql: String, vararg values: Any?, read: (ResultSet) -> T): List<T> = prepareStatement(sql).use {
    it.bind(values)
    it.executeQuery().use { rows -> buildList { while (rows.next()) add(read(rows)) } }
}

/** The first row of one query, or null when there is none. */
internal fun <T> Connection.first(sql: String, vararg values: Any?, read: (ResultSet) -> T): T? = prepareStatement(sql).use {
    it.bind(values)
    it.executeQuery().use { rows -> if (rows.next()) read(rows) else null }
}

internal fun Connection.exists(sql: String, vararg values: Any?): Boolean = first(sql, *values) { true } == true

internal fun ResultSet.uuid(column: Int): UUID = getObject(column, UUID::class.java)

private fun PreparedStatement.bind(values: Array<out Any?>) = values.forEachIndexed { index, value -> setObject(index + 1, value) }
