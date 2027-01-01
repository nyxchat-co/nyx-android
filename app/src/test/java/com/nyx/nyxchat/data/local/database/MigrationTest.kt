package com.nyx.nyxchat.data.local.database

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

/**
 * A database of the first public release, built from the schema that release exported and filled, opens under this build: Room runs
 * [MIGRATIONS] and refuses the file unless the result is the schema of the entities.
 */
@RunWith(RobolectricTestRunner::class)
class MigrationTest {
    private val context = RuntimeEnvironment.getApplication()
    private val file = context.getDatabasePath("released.db").apply { parentFile!!.mkdirs() }
    private var opened: AppDatabase? = null

    @After
    fun tearDown() {
        opened?.close()
        context.deleteDatabase(file.name)
    }

    private fun released(): SQLiteDatabase {
        val schema = JSONObject(File("schemas/com.nyx.nyxchat.data.local.database.AppDatabase/35.json").readText()).getJSONObject("database")
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)
        val entities = schema.getJSONArray("entities")
        for (i in 0 until entities.length()) {
            val entity = entities.getJSONObject(i)
            val table = entity.getString("tableName")
            db.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
            val indices = entity.optJSONArray("indices") ?: continue
            for (j in 0 until indices.length()) db.execSQL(indices.getJSONObject(j).getString("createSql").replace("\${TABLE_NAME}", table))
        }
        val setup = schema.getJSONArray("setupQueries")
        for (i in 0 until setup.length()) db.execSQL(setup.getString(i))
        db.version = 35
        return db
    }

    /** A row of [values]; every other column that must hold something gets the zero of its type. */
    private fun SQLiteDatabase.row(table: String, vararg values: Pair<String, Any>) {
        val given = values.toMap()
        val cv = ContentValues()
        val columns = mutableSetOf<String>()
        rawQuery("PRAGMA table_info($table)", null).use { c ->
            while (c.moveToNext()) {
                val name = c.getString(c.getColumnIndexOrThrow("name"))
                val type = c.getString(c.getColumnIndexOrThrow("type"))
                columns += name
                val value = given[name] ?: if (c.getInt(c.getColumnIndexOrThrow("notnull")) == 0) {
                    continue
                } else if (type == "TEXT") {
                    ""
                } else if (type == "BLOB") {
                    ByteArray(0)
                } else {
                    0
                }
                when (value) {
                    is String -> cv.put(name, value)
                    is ByteArray -> cv.put(name, value)
                    else -> cv.put(name, (value as Number).toLong())
                }
            }
        }
        require(columns.containsAll(given.keys)) { "$table has no column ${given.keys - columns}" }
        insertOrThrow(table, null, cv)
    }

    private fun Cursor.rows(): List<List<Any?>> = use { c ->
        buildList {
            while (c.moveToNext()) {
                add((0 until c.columnCount).map { if (c.getType(it) == Cursor.FIELD_TYPE_BLOB) c.getBlob(it).toList() else c.getString(it) })
            }
        }
    }

    private val filled = listOf("conversations", "contacts", "conversation_avatars", "messages")

    private fun SupportSQLiteDatabase.all(table: String) = query("SELECT * FROM $table").rows()

    private fun SupportSQLiteDatabase.count(table: String) = all(table).size

    @Test
    fun `a filled database of the first release keeps its rows and gains the empty table of contact pictures`() {
        val old = released()
        old.row("conversations", "id" to "c1", "display_name" to "Ana", "participants" to "[]", "type" to "DIRECT", "status" to "ACTIVE", "has_avatar" to 1)
        old.row("contacts", "id" to "c1", "did" to "did:peer:ana", "display_name" to "Ana", "nickname" to "Mum")
        old.row("conversation_avatars", "conversation_id" to "c1", "jpeg" to byteArrayOf(-1, -40, -1, 7))
        old.row("messages", "id" to "m1", "conversation_id" to "c1", "content" to "hello")
        val before = filled.associateWith { old.rawQuery("SELECT * FROM $it", null).rows() }
        old.close()

        val database = Room.databaseBuilder(context, AppDatabase::class.java, file.name)
            .addMigrations(*MIGRATIONS)
            .allowMainThreadQueries()
            .build()
            .also { opened = it }
        val db = database.openHelper.writableDatabase

        assertEquals(before, filled.associateWith { db.all(it) })
        assertEquals(0, db.count("contact_pictures"))
        assertEquals("no closing is held of a device that was linked before", 0, db.count("device_closings"))
        db.execSQL("INSERT INTO contact_pictures (conversation_id, jpeg, rev) VALUES ('c1', x'ffd8ff', 1)")
        db.execSQL("DELETE FROM conversations WHERE id = 'c1'")
        assertEquals("the picture goes with the chat", 0, db.count("contact_pictures"))
    }

    @Test
    fun `a control frame queued before the upgrade stays queued and tells of no removal`() {
        val old = released()
        old.row("conversations", "id" to "c1", "participants" to "[]", "type" to "DIRECT", "status" to "ACTIVE")
        old.row("message_control_outbox", "kind" to "DEVICES", "conversation_id" to "c1", "recipient_did" to "did:peer:ana", "queued_at" to 5)
        val before = old.rawQuery("SELECT * FROM message_control_outbox", null).rows().single()
        old.close()

        val database = Room.databaseBuilder(context, AppDatabase::class.java, file.name)
            .addMigrations(*MIGRATIONS)
            .allowMainThreadQueries()
            .build()
            .also { opened = it }

        assertEquals(before + "0", database.openHelper.writableDatabase.all("message_control_outbox").single())
    }

    @Test
    fun `a leave queued before the upgrade stays queued and hands the group to nobody`() {
        val old = released()
        old.row("group_leave_outbox", "group_id" to "g1", "our_group_did" to "did:peer:us", "recipient_did" to "did:peer:bob", "queued_at" to 5, "erase" to 1)
        val before = old.rawQuery("SELECT * FROM group_leave_outbox", null).rows().single()
        old.close()

        val database = Room.databaseBuilder(context, AppDatabase::class.java, file.name)
            .addMigrations(*MIGRATIONS)
            .allowMainThreadQueries()
            .build()
            .also { opened = it }

        assertEquals(before + listOf(null), database.openHelper.writableDatabase.all("group_leave_outbox").single())
    }
}
