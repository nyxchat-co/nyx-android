package com.nyx.nyxchat.data.backup

/** A statement the schema refused: a constraint failed, which an archive row can cause and a full disk cannot. */
class SqlConstraintException(cause: Throwable) : Exception(cause)

enum class ColumnType { NULL, INTEGER, FLOAT, TEXT, BLOB }

/** The current row of a result, read by column index. Valid only inside the `query` block that made it. */
interface RawCursor {
    val columnCount: Int

    fun next(): Boolean

    fun columnName(index: Int): String

    fun type(index: Int): ColumnType

    fun isNull(index: Int): Boolean

    fun long(index: Int): Long

    fun double(index: Int): Double

    fun text(index: Int): String

    fun blob(index: Int): ByteArray
}

/** Plain SQL inside one [BackupDatabase.transaction]. Arguments are bound, never spliced into the text. */
interface RawSql {
    suspend fun <T> query(sql: String, args: List<Any?> = emptyList(), read: (RawCursor) -> T): T

    /** @throws SqlConstraintException when a constraint fails */
    suspend fun execute(sql: String, args: List<Any?> = emptyList())
}

/** The database as the backup sees it: one transaction at a time, over whatever opens it on the platform. */
interface BackupDatabase {
    suspend fun <T> transaction(block: suspend RawSql.() -> T): T

    suspend fun clearAllTables()
}

suspend fun RawSql.schemaVersion(): Int = query("PRAGMA user_version") {
    it.next()
    it.long(0).toInt()
}
