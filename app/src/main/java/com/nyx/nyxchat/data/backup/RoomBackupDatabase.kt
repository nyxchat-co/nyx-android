package com.nyx.nyxchat.data.backup

import android.database.Cursor
import android.database.SQLException
import android.database.sqlite.SQLiteConstraintException
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteStatement

/**
 * The backup's view of the app database on Android: Room's own transaction, and plain SQL over the SupportSQLite database it opened.
 * Room's `useWriterConnection` is not used: it is unsafe over the SupportSQLite SQLCipher factory.
 */
internal class RoomBackupDatabase(private val database: RoomDatabase) : BackupDatabase {
    override suspend fun <T> transaction(block: suspend RawSql.() -> T): T {
        var failure: Throwable? = null
        return try {
            database.withTransaction {
                val sql = SupportRawSql(database.openHelper.writableDatabase)
                try {
                    sql.block()
                } catch (e: Throwable) {
                    failure = e
                    throw e
                } finally {
                    sql.close()
                }
            }
        } catch (e: SQLException) {
            // On a full disk SQLite rolls back by itself, and Room's own rollback then fails in place of the reason
            throw failure ?: e
        }
    }

    override suspend fun clearAllTables() = database.clearAllTables()
}

private class SupportRawSql(private val db: SupportSQLiteDatabase) : RawSql {
    private val statements = HashMap<String, SupportSQLiteStatement>()

    override suspend fun <T> query(sql: String, args: List<Any?>, read: (RawCursor) -> T): T = db.query(SimpleSQLiteQuery(sql, args.toTypedArray())).use { read(CursorRows(it)) }

    override suspend fun execute(sql: String, args: List<Any?>) {
        val statement = statements.getOrPut(sql) { db.compileStatement(sql) }
        statement.clearBindings()
        SimpleSQLiteQuery.bind(statement, args.toTypedArray())
        try {
            statement.execute()
        } catch (e: SQLiteConstraintException) {
            throw SqlConstraintException(e)
        }
    }

    fun close() = statements.values.forEach { it.close() }
}

internal class CursorRows(private val cursor: Cursor) : RawCursor {
    override val columnCount: Int get() = cursor.columnCount

    override fun next() = cursor.moveToNext()

    override fun columnName(index: Int): String = cursor.getColumnName(index)

    override fun type(index: Int) = when (cursor.getType(index)) {
        Cursor.FIELD_TYPE_NULL -> ColumnType.NULL
        Cursor.FIELD_TYPE_INTEGER -> ColumnType.INTEGER
        Cursor.FIELD_TYPE_FLOAT -> ColumnType.FLOAT
        Cursor.FIELD_TYPE_BLOB -> ColumnType.BLOB
        else -> ColumnType.TEXT
    }

    override fun isNull(index: Int) = cursor.isNull(index)

    override fun long(index: Int) = cursor.getLong(index)

    override fun double(index: Int) = cursor.getDouble(index)

    override fun text(index: Int): String = cursor.getString(index)

    override fun blob(index: Int): ByteArray = cursor.getBlob(index)
}
