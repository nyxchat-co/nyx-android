package com.nyx.nyxchat.data.storage

import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteFullException
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.spy
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** The VACUUM runs only when the free pages add up to 512 KiB; the checkpoint runs either way. */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class RoomDatabaseCompactionTest {
    private lateinit var database: TestAppDatabase

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun freePages(): Long = database.openHelper.writableDatabase.query("PRAGMA freelist_count").use {
        it.moveToFirst()
        it.getLong(0)
    }

    @Test
    fun `free pages under 512 KiB are left, and from 512 KiB up they are vacuumed`() = runTest {
        val db = database.openHelper.writableDatabase
        db.execSQL("CREATE TABLE scratch (id INTEGER PRIMARY KEY, body BLOB)")
        val compaction = RoomDatabaseCompaction({ db }, Dispatchers.Unconfined)
        // One 4000 byte row fills one page, whatever the page size is not smaller than that
        for ((rows, vacuumed) in listOf(10 to false, 400 to true)) {
            db.execSQL("DELETE FROM scratch")
            db.execSQL("VACUUM")
            for (i in 1..rows) db.execSQL("INSERT INTO scratch (body) VALUES (zeroblob(4000))")
            db.execSQL("DELETE FROM scratch")
            val before = freePages()
            assertTrue(before > 0)

            compaction.compact()

            assertEquals("rows=$rows", vacuumed, freePages() == 0L)
        }
    }

    @Test
    fun `the checkpoint still runs when the vacuum throws`() = runTest {
        val db = database.openHelper.writableDatabase
        db.execSQL("CREATE TABLE scratch (id INTEGER PRIMARY KEY, body BLOB)")
        for (i in 1..400) db.execSQL("INSERT INTO scratch (body) VALUES (zeroblob(4000))")
        db.execSQL("DELETE FROM scratch")
        val statements = ArrayList<String>()
        val spied = spy(db)
        doThrow(SQLiteFullException("full")).whenever(spied).execSQL("VACUUM")
        doAnswer {
            statements += it.getArgument<String>(0)
            db.query(it.getArgument<String>(0))
        }.whenever(spied).query(any<String>())

        runCatching { RoomDatabaseCompaction({ spied }, Dispatchers.Unconfined).compact() }

        assertTrue(statements.any { it.contains("wal_checkpoint") })
    }

    /** Framework SQLite on a file in WAL mode: SQLCipher is not loaded in unit tests. */
    @Test
    fun `a file in WAL mode with an open reader compacts and reads back afterwards`() = runTest {
        val file = File.createTempFile("wal", ".db")
        try {
            val db = SQLiteDatabase.openOrCreateDatabase(file, null)
            db.enableWriteAheadLogging()
            db.execSQL("CREATE TABLE scratch (id INTEGER PRIMARY KEY, body BLOB)")
            for (i in 1..400) db.execSQL("INSERT INTO scratch (body) VALUES (zeroblob(4000))")
            db.execSQL("DELETE FROM scratch WHERE id > 1")
            val reader = db.rawQuery("SELECT id FROM scratch", null)
            reader.moveToFirst()

            val openHelper = FrameworkSQLiteOpenHelperFactory().create(
                SupportSQLiteOpenHelper.Configuration.builder(RuntimeEnvironment.getApplication()).name(file.path).callback(NoSchema).build(),
            )
            RoomDatabaseCompaction({ openHelper.writableDatabase }, Dispatchers.Unconfined).compact()
            reader.close()
            openHelper.close()
            db.close()

            val reopened = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY)
            reopened.rawQuery("SELECT id FROM scratch", null).use {
                assertTrue(it.moveToFirst())
                assertEquals(1, it.getInt(0))
            }
            reopened.close()
        } finally {
            file.delete()
        }
    }

    private object NoSchema : SupportSQLiteOpenHelper.Callback(1) {
        override fun onCreate(db: SupportSQLiteDatabase) = Unit
        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }
}
