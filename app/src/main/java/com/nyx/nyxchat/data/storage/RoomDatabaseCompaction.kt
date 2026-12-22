package com.nyx.nyxchat.data.storage

import androidx.sqlite.db.SupportSQLiteDatabase
import com.nyx.nyxchat.data.local.database.AppDatabase
import com.nyx.nyxchat.di.IoDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Deleted rows leave free pages inside the file, and the write-ahead log keeps growing until it is
 * checkpointed. A VACUUM runs only when the free pages add up to
 * [DatabaseCompaction.VACUUM_MIN_FREE_BYTES]; the checkpoint always runs and truncates the log.
 */
@Singleton
class RoomDatabaseCompaction(
    private val database: () -> SupportSQLiteDatabase,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : DatabaseCompaction {
    @Inject
    constructor(database: AppDatabase, @IoDispatcher ioDispatcher: CoroutineDispatcher) : this({ database.openHelper.writableDatabase }, ioDispatcher)

    override suspend fun compact() = withContext(ioDispatcher) {
        val db = database()
        val freeBytes = db.pragmaLong("freelist_count") * db.pragmaLong("page_size")
        try {
            if (freeBytes >= DatabaseCompaction.VACUUM_MIN_FREE_BYTES) db.execSQL("VACUUM")
        } finally {
            db.query("PRAGMA wal_checkpoint(TRUNCATE)").use { it.moveToFirst() }
        }
    }

    private fun SupportSQLiteDatabase.pragmaLong(name: String): Long = query("PRAGMA $name").use { if (it.moveToFirst()) it.getLong(0) else 0L }
}
