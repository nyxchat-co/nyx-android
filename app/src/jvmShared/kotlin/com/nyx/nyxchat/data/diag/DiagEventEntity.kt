package com.nyx.nyxchat.data.diag

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query

/** One line of the diagnostic log, as `diag_line` wrote it. [at] is the line's own time, floored to 10 minutes. */
@Entity(tableName = "diag_event")
data class DiagEventEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0,

    @ColumnInfo(name = "at")
    val at: Long,

    @ColumnInfo(name = "line")
    val line: String,
)

@Dao
interface DiagEventDao {
    @Insert
    suspend fun insert(rows: List<DiagEventEntity>)

    @Query("SELECT line FROM diag_event ORDER BY id")
    suspend fun lines(): List<String>

    @Query("SELECT COUNT(*) FROM diag_event")
    suspend fun count(): Int

    /** Drops the lines older than [cutoff] and every line but the newest [keep]. */
    @Query("DELETE FROM diag_event WHERE at < :cutoff OR id <= (SELECT MAX(id) FROM diag_event) - :keep")
    suspend fun sweep(cutoff: Long, keep: Int)

    @Query("DELETE FROM diag_event")
    suspend fun clear()
}
