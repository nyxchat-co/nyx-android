package com.nyx.nyxchat.data.local.database.dao

import androidx.room.Dao
import androidx.room.Query
import com.nyx.nyxchat.data.local.database.entity.AccountEntity
import kotlinx.coroutines.flow.Flow

/**
 * The one row of `account`. Each column has its own writer (the profile screens, the mediator
 * socket, a restore), so each is set by an upsert of that column alone, which never carries a
 * stale copy of another.
 */
@Dao
interface AccountDao {

    /** The row, or null while nothing has been stored. */
    @Query("SELECT * FROM account WHERE id = 0")
    suspend fun get(): AccountEntity?

    @Query("INSERT INTO account (id, display_name) VALUES (0, :displayName) ON CONFLICT(id) DO UPDATE SET display_name = excluded.display_name")
    suspend fun setDisplayName(displayName: String)

    @Query("INSERT INTO account (id, name_rev) VALUES (0, :nameRev) ON CONFLICT(id) DO UPDATE SET name_rev = excluded.name_rev")
    suspend fun setNameRev(nameRev: Long)

    @Query("SELECT avatar_rev FROM account WHERE id = 0")
    fun observeAvatarRev(): Flow<Long?>

    @Query("INSERT INTO account (id, avatar_rev) VALUES (0, :avatarRev) ON CONFLICT(id) DO UPDATE SET avatar_rev = excluded.avatar_rev")
    suspend fun setAvatarRev(avatarRev: Long)

    @Query("INSERT INTO account (id, avatar) VALUES (0, :avatar) ON CONFLICT(id) DO UPDATE SET avatar = excluded.avatar")
    suspend fun setAvatar(avatar: String)

    /** Sets the mediator DID, or removes it when [mediatorDid] is null. */
    @Query("INSERT INTO account (id, mediator_did) VALUES (0, :mediatorDid) ON CONFLICT(id) DO UPDATE SET mediator_did = excluded.mediator_did")
    suspend fun setMediatorDid(mediatorDid: String?)

    @Query("SELECT wake_pad_seed FROM account WHERE id = 0")
    suspend fun wakePadSeed(): String?

    /** Stores [seed] unless there is one already, so two callers end up with the same seed. */
    @Query("INSERT INTO account (id, wake_pad_seed) VALUES (0, :seed) ON CONFLICT(id) DO UPDATE SET wake_pad_seed = COALESCE(account.wake_pad_seed, excluded.wake_pad_seed)")
    suspend fun createWakePadSeed(seed: String)
}
