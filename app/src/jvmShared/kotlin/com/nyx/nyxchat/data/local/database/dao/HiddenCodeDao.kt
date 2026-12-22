package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.nyx.nyxchat.data.local.database.entity.HiddenCodeEntity

/** The one row that holds the tag of the secret code. */
@Dao
interface HiddenCodeDao {

    /** The stored salt and tag, or null while no code is set. */
    @Query("SELECT * FROM hidden_code WHERE id = 0")
    suspend fun get(): HiddenCodeEntity?

    /** Sets the code, replacing the one before. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(row: HiddenCodeEntity)

    /** Removes the code, if there is one. */
    @Query("DELETE FROM hidden_code WHERE id = 0")
    suspend fun clear()
}
