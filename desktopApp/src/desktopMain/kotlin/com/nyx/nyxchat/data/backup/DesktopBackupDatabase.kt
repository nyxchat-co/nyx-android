package com.nyx.nyxchat.data.backup

import androidx.room.PooledConnection
import androidx.room.RoomDatabase
import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import androidx.sqlite.SQLITE_DATA_BLOB
import androidx.sqlite.SQLITE_DATA_FLOAT
import androidx.sqlite.SQLITE_DATA_INTEGER
import androidx.sqlite.SQLITE_DATA_NULL
import androidx.sqlite.SQLiteException
import androidx.sqlite.SQLiteStatement

class DesktopBackupDatabase(private val database: RoomDatabase) : BackupDatabase {
    override suspend fun <T> transaction(block: suspend RawSql.() -> T): T = database.useWriterConnection { writer ->
        writer.immediateTransaction { ConnectionSql(this).block() }
    }

    override suspend fun clearAllTables() {
        database.useWriterConnection { writer ->
            writer.immediateTransaction {
                val sql = ConnectionSql(this)
                val tables = sql.query("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name NOT IN ('room_master_table')") { rows ->
                    buildList { while (rows.next()) add(rows.text(0)) }
                }
                sql.execute("PRAGMA defer_foreign_keys = TRUE")
                for (table in tables) sql.execute("DELETE FROM \"$table\"")
            }
        }
    }
}

private class ConnectionSql(private val connection: PooledConnection) : RawSql {
    override suspend fun <T> query(sql: String, args: List<Any?>, read: (RawCursor) -> T): T = connection.usePrepared(sql) { statement ->
        bind(statement, args)
        read(StatementRows(statement))
    }

    override suspend fun execute(sql: String, args: List<Any?>) {
        try {
            connection.usePrepared(sql) { statement ->
                bind(statement, args)
                statement.step()
            }
        } catch (e: SQLiteException) {
            if (e.message?.contains("constraint", ignoreCase = true) == true) throw SqlConstraintException(e)
            throw e
        }
    }

    private fun bind(statement: SQLiteStatement, args: List<Any?>) {
        args.forEachIndexed { index, value ->
            val position = index + 1
            when (value) {
                null -> statement.bindNull(position)
                is Long -> statement.bindLong(position, value)
                is Int -> statement.bindLong(position, value.toLong())
                is Double -> statement.bindDouble(position, value)
                is String -> statement.bindText(position, value)
                is ByteArray -> statement.bindBlob(position, value)
                else -> throw IllegalArgumentException("Cannot bind ${value.javaClass.simpleName}")
            }
        }
    }
}

private class StatementRows(private val statement: SQLiteStatement) : RawCursor {
    override val columnCount: Int get() = statement.getColumnCount()

    override fun next() = statement.step()

    override fun columnName(index: Int): String = statement.getColumnName(index)

    override fun type(index: Int) = when (statement.getColumnType(index)) {
        SQLITE_DATA_NULL -> ColumnType.NULL
        SQLITE_DATA_INTEGER -> ColumnType.INTEGER
        SQLITE_DATA_FLOAT -> ColumnType.FLOAT
        SQLITE_DATA_BLOB -> ColumnType.BLOB
        else -> ColumnType.TEXT
    }

    override fun isNull(index: Int) = statement.isNull(index)

    override fun long(index: Int) = statement.getLong(index)

    override fun double(index: Int) = statement.getDouble(index)

    override fun text(index: Int): String = statement.getText(index)

    override fun blob(index: Int): ByteArray = statement.getBlob(index)
}
