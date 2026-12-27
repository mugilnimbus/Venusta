package com.venusta.app.data

import android.database.sqlite.SQLiteDatabase
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * An app update opens the database that an earlier version left, and keeps every row of the tables that still exist.
 * Each earlier database is built from its exported schema in android/app/schemas.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DatabaseUpdateTest {
    private val context = RuntimeEnvironment.getApplication()
    private val versions = schemas.listFiles { file -> file.extension == "json" }!!.map { it.nameWithoutExtension.toInt() }.sorted()

    @Test fun `every earlier database opens and keeps its rows`() {
        for (version in versions.dropLast(1)) {
            val name = "update-from-$version.db"
            val entities = schema(version).getJSONArray("entities")
            val before = mutableMapOf<String, Map<String, String?>>()
            SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(name).apply { parentFile!!.mkdirs() }, null).use { old ->
                for (i in 0 until entities.length()) {
                    val entity = entities.getJSONObject(i)
                    val table = entity.getString("tableName")
                    fun sql(text: String) = old.execSQL(text.replace("\${TABLE_NAME}", table))
                    sql(entity.getString("createSql"))
                    entity.optJSONArray("indices")?.let { list -> for (n in 0 until list.length()) sql(list.getJSONObject(n).getString("createSql")) }
                    val fields = entity.getJSONArray("fields").let { list -> (0 until list.length()).map(list::getJSONObject) }
                    old.execSQL(
                        "INSERT INTO `$table` (${fields.joinToString { "`${it.getString("columnName")}`" }}) VALUES (${fields.joinToString { "?" }})",
                        fields.map<JSONObject, Any> { if (it.getString("affinity") == "INTEGER") 1L else "$table.${it.getString("columnName")}" }.toTypedArray()
                    )
                    before[table] = old.firstRow(table)
                }
                val setup = schema(version).getJSONArray("setupQueries")
                for (n in 0 until setup.length()) old.execSQL(setup.getString(n))
                old.version = version
            }

            // Opening runs the updates, and Room compares the result with the current tables.
            val database = FinanceDatabase.open(context, name)
            val opened = runCatching { database.openHelper.writableDatabase.version }
            database.close()
            assertEquals("update from version $version: ${opened.exceptionOrNull()?.message}", versions.last(), opened.getOrNull())
            SQLiteDatabase.openDatabase(context.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READONLY).use { updated ->
                val kept = schema(versions.last()).getJSONArray("entities").let { list -> (0 until list.length()).map { list.getJSONObject(it).getString("tableName") } }
                before.filterKeys { it in kept }.forEach { (table, row) ->
                    val now = updated.firstRow(table)
                    assertEquals("update from version $version changed a row of $table", row, now.filterKeys(row::containsKey))
                }
            }
        }
    }

    /**
     * Changed tables need a new database version and an update step. Without them, every installed app fails to open its ledger.
     * If this fails: put the released schema file back, raise the version in FinanceDatabase, add its Migration, then add the new line here.
     */
    @Test fun `a released schema never changes`() {
        val released = mapOf(
            1 to "96da4389013b14ae869501367ceb7383",
            2 to "86022e7cbcfa5db2da283d98397dc526",
            3 to "38ba976574e1986be327964d6fc18580",
            4 to "9321e0d2bf6d77d258b7b95878075816",
            5 to "a594ea84bb57c5a56b19edfb9c24a6c0",
            6 to "6a516af24a298784c65535a3fc7edabe",
            7 to "dc0b3ae637f44b52a4a6943a40f23ccf",
            8 to "8c3400469d03c5019588bc4a1baf31d7",
            9 to "a5eae2de665424498e245182df971091"
        )
        assertEquals(released, versions.associateWith { schema(it).getString("identityHash") })
    }

    private fun schema(version: Int) = JSONObject(File(schemas, "$version.json").readText()).getJSONObject("database")

    private fun SQLiteDatabase.firstRow(table: String): Map<String, String?> = rawQuery("SELECT * FROM `$table`", null).use { cursor ->
        assertTrue("$table lost its row", cursor.moveToFirst())
        cursor.columnNames.associateWith { cursor.getString(cursor.getColumnIndexOrThrow(it)) }
    }

    private companion object {
        val schemas = generateSequence(File("").absoluteFile) { it.parentFile }.flatMap { sequenceOf(File(it, "schemas"), File(it, "app/schemas")) }
            .map { File(it, "com.venusta.app.data.FinanceDatabase") }.first { it.isDirectory }
    }
}
