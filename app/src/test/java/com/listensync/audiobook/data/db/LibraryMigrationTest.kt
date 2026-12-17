package com.listensync.audiobook.data.db

import androidx.sqlite.db.SupportSQLiteDatabase
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.DriverManager
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryMigrationTest {
    @Test fun migratesV1ThroughV6AndPreservesDataAndConstraints() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { db ->
            db.exec("PRAGMA foreign_keys = ON")
            db.createSchema(1)
            db.exec("INSERT INTO books VALUES ('book','示例有声书','演播者','content://tree',1,25000,2,123)")
            db.exec("INSERT INTO chapters VALUES ('ch1','book',0,'第一章','content://ch1',10000)")
            db.exec("INSERT INTO chapters VALUES ('ch2','book',1,'第二章','content://ch2',15000)")
            db.exec("INSERT INTO playback_progress VALUES ('book','ch2',4200,456)")

            val migrations = listOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)
            for (migration in migrations) {
                assertEquals(listOf(listOf(migration.startVersion.toString())), db.rows("PRAGMA user_version"))
                val before = db.tableNames().associateWith { table ->
                    val columns = db.rows("PRAGMA table_info('$table')").joinToString { "\"${it[1]}\"" }
                    columns to db.rows("SELECT $columns FROM \"$table\" ORDER BY rowid")
                }
                db.autoCommit = false
                migration.migrate(db.asSupportDatabase())
                db.exec("PRAGMA user_version = ${migration.endVersion}")
                db.commit()
                db.autoCommit = true

                DriverManager.getConnection("jdbc:sqlite::memory:").use { fresh ->
                    fresh.createSchema(migration.endVersion)
                    assertEquals(fresh.structure(), db.structure())
                }
                assertTrue(db.rows("PRAGMA foreign_key_check").isEmpty())
                val removed = if (migration.endVersion == 6) {
                    setOf("chapter_comments", "chapter_comment_fetches", "custom_comment_sources")
                } else emptySet()
                assertEquals(removed, before.keys - db.tableNames())
                for ((table, previous) in before - removed) {
                    val (columns, oldRows) = previous
                    assertEquals("$table after v${migration.endVersion}", oldRows,
                        db.rows("SELECT $columns FROM \"$table\" ORDER BY rowid"))
                }
                db.seedNewTables(migration.endVersion)
            }

            assertEquals(listOf(listOf("6")), db.rows("PRAGMA user_version"))
            assertEquals(listOf(listOf("0", "0")), db.rows("SELECT skipIntroSeconds, skipOutroSeconds FROM books"))
            assertEquals(List(2) { listOf("0", null) }, db.rows("SELECT clipStartMs, clipEndMs FROM chapters"))
            assertEquals(listOf(listOf("ok")), db.rows("PRAGMA integrity_check"))
            db.exec("UPDATE books SET skipIntroSeconds=15, skipOutroSeconds=30 WHERE id='book'")
            db.exec("UPDATE chapters SET clipStartMs=10000, clipEndMs=25000 WHERE id='ch2'")
            assertEquals(listOf(listOf("15", "30", "10000", "25000")), db.rows(
                "SELECT skipIntroSeconds, skipOutroSeconds, clipStartMs, clipEndMs FROM books JOIN chapters ON books.id=bookId WHERE chapters.id='ch2'",
            ))

            db.exec("DELETE FROM chapters WHERE id='ch2'")
            assertTrue(db.rows("SELECT * FROM playback_progress").isEmpty())
            assertEquals(listOf(listOf(null)), db.rows("SELECT mappedAudioChapterId FROM novel_chapters"))
            db.exec("DELETE FROM books WHERE id='book'")
            for (table in db.tableNames() - "room_master_table") {
                assertTrue("$table should cascade", db.rows("SELECT * FROM \"$table\"").isEmpty())
            }
        }
    }

    private fun Connection.seedNewTables(version: Int) {
        when (version) {
            2 -> {
                exec("INSERT INTO chapter_transcripts VALUES ('ch1','ASR_OFFLINE','离线模型',200)")
                exec("INSERT INTO transcript_segments VALUES (1,'ch1',0,100,200,'一段文稿')")
            }
            3 -> {
                exec("INSERT INTO novels VALUES ('book','示例小说','TXT',1,300)")
                exec("INSERT INTO novel_chapters VALUES ('n1','book',0,'第二章','小说正文','ch2')")
                exec("INSERT INTO chapter_asr_cache VALUES ('ch1','离线模型','[]',300)")
            }
            4 -> {
                exec("INSERT INTO chapter_comment_fetches VALUES ('ch1','s','来源','条件','q','r',NULL,NULL,400,1)")
                exec("INSERT INTO chapter_comments VALUES (1,'ch1','s','ext',0,'作者','评论',NULL,3,1,'来源',NULL)")
                exec("INSERT INTO custom_comment_sources VALUES ('custom','自定义',1,'{}',400)")
            }
        }
    }

    private fun Connection.createSchema(version: Int) {
        val path = "/com.listensync.audiobook.data.db.LibraryDatabase/$version.json"
        val exported = checkNotNull(LibraryMigrationTest::class.java.getResourceAsStream(path))
            .bufferedReader().use { it.readText() }
        val schema = Json.parseToJsonElement(exported).jsonObject.getValue("database").jsonObject
        for (entity in schema.getValue("entities").jsonArray.map { it.jsonObject }) {
            val table = entity.getValue("tableName").jsonPrimitive.content
            exec(entity.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            for (index in entity["indices"]?.jsonArray.orEmpty()) {
                exec(index.jsonObject.getValue("createSql").jsonPrimitive.content.replace("\${TABLE_NAME}", table))
            }
        }
        for (query in schema.getValue("setupQueries").jsonArray) exec(query.jsonPrimitive.content)
        exec("PRAGMA user_version = $version")
    }

    private fun Connection.structure() = tableNames().associateWith { table ->
        mapOf(
            "columns" to rows("PRAGMA table_info('$table')").map { it.drop(1) }.toSet(),
            "foreignKeys" to rows("PRAGMA foreign_key_list('$table')").groupBy { it.first() }.values
                .map { list -> list.map { it.drop(1) } }.toSet(),
            "indexes" to rows("PRAGMA index_list('$table')").filter { it[3] == "c" }.associate { index ->
                val name = index[1]
                name to (index.drop(2) to rows("PRAGMA index_xinfo('$name')"))
            },
        )
    }

    private fun Connection.tableNames() = rows(
        "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' ORDER BY name",
    ).map { checkNotNull(it.single()) }

    private fun Connection.exec(sql: String) = createStatement().use { it.execute(sql) }

    private fun Connection.rows(sql: String): List<List<String?>> = createStatement().use { statement ->
        statement.executeQuery(sql).use { cursor ->
            buildList {
                while (cursor.next()) add(List(cursor.metaData.columnCount) { cursor.getString(it + 1) })
            }
        }
    }

    // Run the production Migration instances through the same SQL entry point as Room.
    private fun Connection.asSupportDatabase(): SupportSQLiteDatabase {
        val type = SupportSQLiteDatabase::class.java
        return Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
            check(method.name == "execSQL" && args?.size == 1)
            exec(checkNotNull(args)[0] as String)
            null
        } as SupportSQLiteDatabase
    }
}
