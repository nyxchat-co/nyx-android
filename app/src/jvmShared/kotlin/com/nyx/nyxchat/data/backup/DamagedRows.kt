package com.nyx.nyxchat.data.backup

import com.nyx.nyxchat.domain.auth.chatsDamage
import kotlinx.coroutines.CancellationException

/**
 * Finds what still reads in a table with damaged pages. SQLCipher gives a connection up over one such page, so every
 * attempt is a transaction of its own, and this cannot run inside the export's.
 */
internal class DamagedRows(private val database: BackupDatabase) {
    /** The rowids of [table] whose rows read, in order, or null when the whole table reads. */
    suspend fun readable(table: String): LongArray? {
        val rowids = ArrayList<Long>()
        var from = 0L
        var limit = PAGE_ROWS
        var spots = 0
        while (true) {
            val page = read(table, from, limit)
            if (page == null && limit > 1) {
                limit /= 2
            } else if (page == null) {
                if (++spots > MAX_SPOTS) throw ExportScopeException("A table is damaged in too many places")
                from = readableAfter(table, from) ?: break
                limit = PAGE_ROWS
            } else if (page.isEmpty()) {
                break
            } else {
                rowids += page
                from = page.last() + 1
            }
        }
        return if (spots == 0) null else rowids.toLongArray()
    }

    /** The first rowid past [from], which does not read, from which rows read again; null when nothing past it does. */
    private suspend fun readableAfter(table: String, from: Long): Long? {
        var failing = from
        var step = 1L
        var reading: Long
        while (true) {
            reading = from + step
            if (reading < 0) return null
            if (read(table, reading, 1) != null) break
            failing = reading
            if (step > Long.MAX_VALUE / 2) return null
            step *= 2
        }
        while (reading - failing > 1) {
            val middle = failing + (reading - failing) / 2
            if (read(table, middle, 1) == null) failing = middle else reading = middle
        }
        return reading
    }

    /** Up to [limit] rowids from [from] on, with every column of each row read; null when that meets damage. */
    private suspend fun read(table: String, from: Long, limit: Int): List<Long>? {
        var attempts = 0
        while (true) {
            try {
                return database.transaction {
                    query("SELECT rowid AS $ROWID, * FROM $table NOT INDEXED WHERE rowid >= ? ORDER BY rowid LIMIT $limit", listOf(from)) { cursor ->
                        buildList { while (cursor.next()) add(RowCodec.readRow(cursor).getValue(ROWID) as Long) }
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                val damage = e.chatsDamage() ?: throw e
                if (!damage.elsewhere) return null
                // Another query of the app met the damage and took this one's connection with it: ask again
                if (++attempts == ATTEMPTS) throw e
            }
        }
    }

    private companion object {
        const val ROWID = "nyx_rowid"
        const val PAGE_ROWS = 256
        const val MAX_SPOTS = 256
        const val ATTEMPTS = 5
    }
}
