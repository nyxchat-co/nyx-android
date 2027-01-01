package com.nyx.nyxchat.data.local.database.dao

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.nyx.nyxchat.data.local.database.entity.RatchetAccountEntity
import com.nyx.nyxchat.data.local.database.entity.RatchetPeerEntity
import com.nyx.nyxchat.data.local.database.entity.RatchetSessionEntity

/**
 * DAO of the ratchet tables (`ratchet_accounts`, `ratchet_sessions`, `ratchet_peers`).
 *
 * Every read-modify-write on a blob (encrypt, decrypt, a new account after `bundle`) runs inside
 * one transaction of [com.nyx.nyxchat.data.ratchet.RatchetService], under its per-pair lock, so a
 * returned blob is stored before anything leaves or any handler runs.
 */
@Dao
abstract class RatchetDao {

    @Query("SELECT * FROM ratchet_accounts WHERE our_did = :ourDid")
    abstract suspend fun getAccount(ourDid: String): RatchetAccountEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun putAccount(account: RatchetAccountEntity)

    @Query("DELETE FROM ratchet_accounts WHERE our_did = :ourDid")
    abstract suspend fun deleteAccount(ourDid: String): Int

    @Query("SELECT * FROM ratchet_sessions WHERE our_did = :ourDid AND peer_did = :peerDid ORDER BY last_rx_at DESC, created_at DESC")
    abstract suspend fun sessionsOf(ourDid: String, peerDid: String): List<RatchetSessionEntity>

    @Query("SELECT COUNT(*) FROM ratchet_sessions WHERE our_did = :ourDid AND peer_did = :peerDid")
    abstract suspend fun sessionCount(ourDid: String, peerDid: String): Int

    /**
     * Whether the peer of a pair has written it: a session opened a frame of theirs, or an `init` of theirs was taken, whose session
     * has opened none yet. A session only made to send says nothing.
     */
    @Query(
        "SELECT EXISTS(SELECT 1 FROM ratchet_sessions WHERE our_did = :ourDid AND peer_did = :peerDid AND last_rx_at > 0) " +
            "OR EXISTS(SELECT 1 FROM ratchet_peers WHERE our_did = :ourDid AND peer_did = :peerDid AND last_init_time > 0)",
    )
    abstract suspend fun heardFrom(ourDid: String, peerDid: String): Boolean

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun putSession(session: RatchetSessionEntity)

    @Query("UPDATE ratchet_sessions SET session = :session WHERE session_id = :sessionId")
    abstract suspend fun updateSession(sessionId: String, session: ByteArray): Int

    @Query("UPDATE ratchet_sessions SET session = :session, last_rx_at = :lastRxAt WHERE session_id = :sessionId")
    abstract suspend fun updateSessionAfterReceive(sessionId: String, session: ByteArray, lastRxAt: Long): Int

    @Query("DELETE FROM ratchet_sessions WHERE our_did = :ourDid AND peer_did = :peerDid")
    abstract suspend fun deleteSessionsOf(ourDid: String, peerDid: String): Int

    /** The oldest sessions of a pair beyond [keep], so the pair holds at most [keep] after a new one. */
    @Query(
        "DELETE FROM ratchet_sessions WHERE session_id IN (" +
            "SELECT session_id FROM ratchet_sessions WHERE our_did = :ourDid AND peer_did = :peerDid " +
            "ORDER BY last_rx_at DESC, created_at DESC LIMIT -1 OFFSET :keep)",
    )
    abstract suspend fun trimSessions(ourDid: String, peerDid: String, keep: Int): Int

    @Query("DELETE FROM ratchet_sessions WHERE our_did = :ourDid")
    abstract suspend fun deleteSessionsOfDid(ourDid: String): Int

    /** The identity keys pinned for the peers of [ourDid], again on every change of them. */
    @Query("SELECT peer_did, peer_ik FROM ratchet_peers WHERE our_did = :ourDid")
    abstract fun observePeerKeys(ourDid: String): kotlinx.coroutines.flow.Flow<List<RatchetPeerKey>>

    @Query("SELECT * FROM ratchet_peers WHERE our_did = :ourDid AND peer_did = :peerDid")
    abstract suspend fun getPeer(ourDid: String, peerDid: String): RatchetPeerEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun putPeer(peer: RatchetPeerEntity)

    /** The peers a session was made for whose resend or first frame is still owed. */
    @Query("SELECT * FROM ratchet_peers WHERE resend_owed = 1 OR hello_owed = 1")
    abstract suspend fun peersWithOwedWork(): List<RatchetPeerEntity>

    @Query("UPDATE ratchet_peers SET resend_owed = 0, resend_have_until = NULL WHERE our_did = :ourDid AND peer_did = :peerDid")
    abstract suspend fun clearResendOwed(ourDid: String, peerDid: String): Int

    @Query("UPDATE ratchet_peers SET resend_owed = 1 WHERE our_did = :ourDid AND peer_did = :peerDid")
    abstract suspend fun oweResend(ourDid: String, peerDid: String): Int

    @Query("UPDATE ratchet_peers SET hello_owed = 0 WHERE our_did = :ourDid AND peer_did = :peerDid")
    abstract suspend fun clearHelloOwed(ourDid: String, peerDid: String): Int

    @Query("DELETE FROM ratchet_peers WHERE our_did = :ourDid AND peer_did = :peerDid")
    abstract suspend fun deletePeer(ourDid: String, peerDid: String): Int

    /** [deleteSessionsOf] for every DID of ours. */
    @Query("DELETE FROM ratchet_sessions WHERE peer_did = :peerDid")
    abstract suspend fun deleteSessionsWith(peerDid: String): Int

    /** [deletePeer] for every DID of ours. */
    @Query("DELETE FROM ratchet_peers WHERE peer_did = :peerDid")
    abstract suspend fun deletePeersWith(peerDid: String): Int

    @Query("DELETE FROM ratchet_peers WHERE our_did = :ourDid")
    abstract suspend fun deletePeersOfDid(ourDid: String): Int
}

/** A peer of one of our DIDs and the identity key pinned for it. */
class RatchetPeerKey(
    @ColumnInfo(name = "peer_did")
    val peerDid: String,

    @ColumnInfo(name = "peer_ik", typeAffinity = ColumnInfo.BLOB)
    val peerIk: ByteArray?,
)
