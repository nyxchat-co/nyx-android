package com.nyx.nyxchat.data.ratchet

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.diag.DiagLog
import com.nyx.nyxchat.data.local.database.dao.InboxAdmission
import com.nyx.nyxchat.data.local.database.dao.InboxJournalDao
import com.nyx.nyxchat.data.local.database.dao.RatchetDao
import com.nyx.nyxchat.data.local.database.entity.InboxJournalEntity
import com.nyx.nyxchat.data.local.database.entity.RatchetAccountEntity
import com.nyx.nyxchat.data.local.database.entity.RatchetPeerEntity
import com.nyx.nyxchat.data.local.database.entity.RatchetSessionEntity
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.domain.model.PeerBundle
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import uniffi.navia_core.DiagCode
import uniffi.navia_core.DiagKey
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

/** A send that found no session for the pair: the copy waits (`AWAITING_SESSION`), it does not fail. */
class RatchetNoSessionException : Exception("no ratchet session")

/** Why an `init` is sent. */
enum class InitReason(val wire: String) {
    /** A first bundle, for a peer that has none of ours. */
    NEW("new"),

    /** This device was restored and lost its accounts. */
    RESTORED("restored"),

    /** A frame of the peer's did not decrypt. */
    FAILED("failed"),

    /** The peer's keys were rotated. */
    REKEY("rekey"),
    ;

    companion object {
        fun of(wire: String?): InitReason? = entries.firstOrNull { it.wire == wire }
    }
}

/**
 * A session between [ourDid] and [peerDid] is ready to send on. It is a nudge, not the record of
 * what is owed: what the session still owes the peer is in the database ([OwedWork]), so a nudge
 * nobody collected costs nothing. A [quiet] one was made behind another mailbox's frame, and writes nothing on a held mailbox by itself.
 */
class SessionReady(val ourDid: String, val peerDid: String, val wasHeld: Boolean = false, val quiet: Boolean = false) {
    override fun toString(): String = "SessionReady"
}

/**
 * What the session of a pair still owes the peer, as written in the transaction that made the
 * session and cleared once it is done ([RatchetService.resendDone], [RatchetService.helloDone]).
 *
 * @property hello a first frame, so the peer that sent the `init` gets its session even when
 *   there is nothing to send it
 * @property resend whether the messages the peer may have lost go out again
 * @property haveUntil what the peer says it still holds up to (epoch ms), for the resend
 */
class OwedWork(val ourDid: String, val peerDid: String, val hello: Boolean, val resend: Boolean, val haveUntil: Long?) {
    override fun toString(): String = "OwedWork(hello=$hello, resend=$resend)"
}

/** A frame of the ratchet layer, read off the outer message of a peer frame. */
class RatchetFrame(
    val ourDid: String,
    val peerDid: String,
    val to: List<String>,
    val ct: ByteArray,
    val frameDigest: String,
    /** The outer `created_time` (seconds), what decides a stale pre-reset frame. */
    val createdTimeSeconds: Long,
    /** The signed device list a linked device's pre-key message carries in band, null when it carries none. */
    val devices: ByteArray? = null,
) {
    override fun toString(): String = "RatchetFrame(ct=${ct.size} bytes)"
}

/** What [RatchetService.receive] did with a frame. */
sealed interface ReceiveOutcome {
    /** The frame decrypted (or was a redelivery) and is in the journal as [admission]. */
    class Admitted(val admission: InboxAdmission) : ReceiveOutcome

    /** The frame is settled without a handler: ACK it. */
    class Dropped(val reason: DropReason) : ReceiveOutcome
}

/** Why a ratchet frame reached no handler. */
enum class DropReason {
    /** The key was used or discarded: a duplicate or a frame too old. */
    DUPLICATE,

    /** Sent before our newest session with the peer: a stale pre-reset frame. */
    STALE,

    /** No session opened it; a reset was asked for. */
    RESET_REQUESTED,

    /** The pre-key message names another identity key than the pinned one. */
    MISMATCHED_IDENTITY_KEY,

    /** Not decodable, a low-order key, or an inner message that breaks the id rule. */
    MALFORMED,

    /** A pickle that does not open: a local fault. */
    LOCAL_FAULT,

    /** From a device a newer list dropped: never answered. */
    RETIRED_DEVICE,
}

/** What [RatchetService.acceptInit] did with an `init`. */
enum class InitOutcome {
    /** The sessions were replaced and the identity key pinned. */
    ACCEPTED,

    /** As [ACCEPTED], and a `restored` `init` pinned another identity key than the one held. */
    ACCEPTED_NEW_DEVICE,

    /** As [ACCEPTED_NEW_DEVICE], and the contact of a direct chat is back on the DID it had before its last move. */
    ACCEPTED_FORMER_DID,

    /** The sender is not a peer of the receiving DID. */
    REFUSED_UNKNOWN_PEER,

    /** The `init` is older than one already taken, or older than 30 days. */
    REFUSED_STALE,

    /** The last `init` taken from this peer is under ten minutes old: the same limit the sender keeps. */
    REFUSED_RATE_LIMITED,

    /** The bundle or the frame is not well-formed. */
    REFUSED_MALFORMED,

    /** From a group DID no roster lists yet: kept for a while, see [RatchetService.recheckHeldInits]. */
    HELD,
}

/**
 * The pairwise Olm sessions of this device: tables, the send choke point and the receive step.
 *
 * Every call that moves a blob (`encrypt`, `receive`, a new account after `bundle`) is one
 * transaction: the new blob is stored before the call returns. [encrypt] therefore commits the
 * session state before the frame is packed, let alone sent, so no key can reach the wire and then
 * be reused by a state that rolled back. [receive] decrypts, stores the session and writes the
 * journal row in the same transaction, so a kill leaves either nothing (the redelivered frame
 * decrypts again) or a PENDING row with the plaintext (the replay at the next start runs the
 * handlers), and a redelivery of a frame already journaled is never decrypted a second time.
 *
 * No other lock is taken: Room runs transactions one at a time, so a read-modify-write of a blob
 * inside one cannot interleave with another, and nothing here waits on anything while holding the
 * database.
 */
@Singleton
class RatchetService internal constructor(
    private val dao: RatchetDao,
    private val journal: InboxJournalDao,
    private val transaction: DatabaseTransactionRunner,
    private val cryptoProvider: RatchetCryptoProvider,
    private val directory: RatchetPeerDirectory,
    private val initSender: dagger.Lazy<RatchetInitSender>,
    private val now: () -> Long,
) {
    @Inject
    constructor(
        dao: RatchetDao,
        journal: InboxJournalDao,
        transaction: DatabaseTransactionRunner,
        cryptoProvider: RatchetCryptoProvider,
        directory: RatchetPeerDirectory,
        initSender: dagger.Lazy<RatchetInitSender>,
    ) : this(dao, journal, transaction, cryptoProvider, directory, initSender, { System.currentTimeMillis() })

    private val ready = MutableSharedFlow<SessionReady>(extraBufferCapacity = READY_BUFFER, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /**
     * A session became ready to send on; see [SessionReady]. Emitted after the transaction that made
     * the session has committed, and with no replay: a collector that was not there sweeps
     * [owedWork] and the outbox instead.
     */
    val sessionReady: SharedFlow<SessionReady> = ready.asSharedFlow()

    private val arrivedFrames = MutableSharedFlow<SessionReady>(extraBufferCapacity = READY_BUFFER, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** A frame of [SessionReady.peerDid] to [SessionReady.ourDid] was opened and journaled. No replay; the pair is all it names. */
    val arrived: SharedFlow<SessionReady> = arrivedFrames.asSharedFlow()

    private class HeldInit(val ourDid: String, val peerDid: String, val createdTime: Long, val body: JSONObject, val heldAt: Long)

    private val heldInits = ArrayDeque<HeldInit>()

    /** When this process last took an `init` from each pair (our DID, peer DID); in memory, bounded by the peers we know. */
    private val initTakenAt = java.util.concurrent.ConcurrentHashMap<Pair<String, String>, Long>()

    // send

    /**
     * Encrypts [plaintext] for [peerDid] on the session of the pair that most recently decrypted
     * something, else the newest, and stores the new session blob before returning the ciphertext.
     *
     * @throws RatchetNoSessionException when the pair has no session
     * @throws RatchetCryptoException when the engine refuses
     */
    suspend fun encrypt(ourDid: String, peerDid: String, plaintext: ByteArray): ByteArray = transaction {
        val session = dao.sessionsOf(ourDid, peerDid).firstOrNull() ?: throw RatchetNoSessionException()
        val encrypted = cryptoProvider.get().encrypt(session.session, plaintext)
        dao.updateSession(session.sessionId, encrypted.session)
        encrypted.ct
    }

    /** The identity key pinned for [peerDid] under [ourDid], or null when none is. */
    suspend fun pinnedKey(ourDid: String, peerDid: String): ByteArray? = dao.getPeer(ourDid, peerDid)?.peerIk

    /** Whether the pair has a session to send on. */
    suspend fun hasSession(ourDid: String, peerDid: String): Boolean = dao.sessionCount(ourDid, peerDid) > 0

    /** Whether [ct] is the pre-key message that starts a session. */
    fun isPreKey(ct: ByteArray): Boolean = cryptoProvider.get().isPreKey(ct)

    /** The one-time key the pre-key message [ct] names, or null when [ct] is a normal, truncated or undecodable message. */
    fun preKeyOneTimeKey(ct: ByteArray): ByteArray? = try {
        cryptoProvider.get().preKeyOneTimeKey(ct)
    } catch (e: RatchetCryptoException) {
        null
    }

    /**
     * Pins [ik] as the identity key of [peerDid] under [ourDid], from a signed device list: the pre-key
     * message of that device is then accepted only on this key, not on the first one it shows.
     */
    suspend fun pinPeerKey(ourDid: String, peerDid: String, ik: ByteArray) {
        transaction {
            val peer = dao.getPeer(ourDid, peerDid) ?: RatchetPeerEntity(ourDid, peerDid, peerIk = null, lastInitTime = 0, initSentAt = 0)
            if (peer.peerIk?.contentEquals(ik) != true) dao.putPeer(peer.copy(peerIk = ik))
        }
    }

    // bundles and sessions

    /**
     * A fresh bundle for [ourDid]: its account is made on first use, one one-time key pair (X25519 and ML-KEM-768) is generated
     * and the account holding its private half is stored before the bundle is returned.
     */
    suspend fun mintBundle(ourDid: String): PeerBundle = transaction {
        val crypto = cryptoProvider.get()
        val existing = dao.getAccount(ourDid)
        val bundle = crypto.bundle(existing?.account ?: crypto.newAccount())
        dao.putAccount(RatchetAccountEntity(ourDid, bundle.account, existing?.createdAt ?: now()))
        PeerBundle(bundle.ik, bundle.otk, bundle.kem, bundle.caps)
    }

    /**
     * Starts an outbound session from [ourDid] to [peerDid] on the peer's [bundle], from a source
     * that shares the trust root of the DID it came with (the QR or link, a group invite, a whistle
     * accept), and pins the bundle's identity key. A bundle already in use (the same key, with a
     * session) is a no-op, so a redelivered accept or a retried scan starts nothing twice.
     *
     * @return true when a session was made
     */
    suspend fun startOutbound(ourDid: String, peerDid: String, bundle: PeerBundle, quiet: Boolean = false): Boolean {
        val made = transaction {
            val peer = dao.getPeer(ourDid, peerDid)
            if (peer?.peerIk?.contentEquals(bundle.ik) == true && dao.sessionCount(ourDid, peerDid) > 0) return@transaction false
            makeOutbound(ourDid, peerDid, bundle, replace = false, lastInitTime = null, owed = null)
            true
        }
        if (made) ready.tryEmit(SessionReady(ourDid, peerDid, quiet = quiet))
        return made
    }

    /**
     * Moves the pair of [ourDid] from [oldPeerDid] to [newPeerDid], in one transaction: the sessions
     * and the record of the old peer go, and an outbound session to the new one is started from its
     * [bundle], with the first frame and a resend of what was not delivered owed to it. It is the
     * source's half of a thread rebind (`docs/protocols/whistles.md`, "Handshake messages"): the new lineage is a fresh start,
     * as after an accept, not a continuation of the old root key.
     *
     * [alongside] runs in that transaction, after the pair moved: the caller's own writes for the
     * move, so that the pair and what names it change together. Whatever it throws undoes the move,
     * and the new session is announced ([sessionReady]) only once all of it is committed, so what the
     * flush then serves finds the thread already on the new DID.
     *
     * A new peer that already holds [bundle]'s identity key with a session (the same rebind taken a
     * second time) is kept as it is, so nothing is owed twice; the old peer goes either way.
     *
     * @return true when a session to [newPeerDid] was made
     */
    suspend fun rebindPeer(ourDid: String, oldPeerDid: String, newPeerDid: String, bundle: PeerBundle, alongside: suspend () -> Unit = {}): Boolean {
        val made = transaction {
            val lastInitTime = dao.getPeer(ourDid, oldPeerDid)?.lastInitTime ?: 0L
            dao.deleteSessionsOf(ourDid, oldPeerDid)
            dao.deletePeer(ourDid, oldPeerDid)
            val peer = dao.getPeer(ourDid, newPeerDid)
            val kept = peer?.peerIk?.contentEquals(bundle.ik) == true && dao.sessionCount(ourDid, newPeerDid) > 0
            if (!kept) makeOutbound(ourDid, newPeerDid, bundle, replace = true, lastInitTime = null, owed = Owed(hello = true, resend = true, haveUntil = null))
            alongside()
            // The record of the last init goes with the old peer, and a replayed one must stay refused
            if (lastInitTime > 0) directory.movedAfterInit(oldPeerDid, lastInitTime * MILLIS)
            !kept
        }
        if (made) ready.tryEmit(SessionReady(ourDid, newPeerDid))
        return made
    }

    /** What an accepted `init` leaves owed to its sender. */
    private class Owed(val hello: Boolean, val resend: Boolean, val haveUntil: Long?)

    /** Makes the outbound session; [owed] is added to what the pair already owes, null adds nothing. */
    private suspend fun makeOutbound(ourDid: String, peerDid: String, bundle: PeerBundle, replace: Boolean, lastInitTime: Long?, owed: Owed?) {
        val crypto = cryptoProvider.get()
        val existingAccount = dao.getAccount(ourDid)
        val account = existingAccount?.account ?: crypto.newAccount().also { dao.putAccount(RatchetAccountEntity(ourDid, it, now())) }
        if (replace) dao.deleteSessionsOf(ourDid, peerDid)
        val session = crypto.startOutbound(account, bundle.ik, bundle.otk, bundle.kem, bundle.caps)
        dao.putSession(RatchetSessionEntity(crypto.sessionId(session), ourDid, peerDid, session, now(), lastRxAt = 0))
        dao.trimSessions(ourDid, peerDid, AppConstants.Ratchet.MAX_SESSIONS_PER_PAIR)
        val peer = dao.getPeer(ourDid, peerDid)
        dao.putPeer(
            RatchetPeerEntity(
                ourDid = ourDid,
                peerDid = peerDid,
                peerIk = bundle.ik,
                lastInitTime = lastInitTime ?: peer?.lastInitTime ?: 0,
                initSentAt = peer?.initSentAt ?: 0,
                resendOwed = (owed?.resend ?: false) || peer?.resendOwed == true,
                // A resend already owed and a new one join: the older cut-off covers both
                resendHaveUntil = listOfNotNull(
                    owed?.takeIf { it.resend }?.haveUntil,
                    peer?.takeIf { it.resendOwed }?.resendHaveUntil,
                ).minOrNull(),
                helloOwed = (owed?.hello ?: false) || peer?.helloOwed == true,
            ),
        )
    }

    /** Drops every account, session and peer record of [ourDid]: its keys are gone, or the chat is. */
    suspend fun forgetDid(ourDid: String) {
        transaction {
            dao.deleteSessionsOfDid(ourDid)
            dao.deletePeersOfDid(ourDid)
            dao.deleteAccount(ourDid)
        }
        initTakenAt.keys.removeAll { it.first == ourDid }
        heldUntil.keys.removeAll { it.first == ourDid }
    }

    /**
     * Drops the sessions and record of one peer of [ourDid], with no lock of its own so it runs
     * inside the transaction that removes the member: a removed or departed member is sent nothing
     * more, and nothing is rekeyed.
     */
    suspend fun forgetPeer(ourDid: String, peerDid: String) {
        transaction {
            dao.deleteSessionsOf(ourDid, peerDid)
            dao.deletePeer(ourDid, peerDid)
        }
        initTakenAt.remove(ourDid to peerDid)
        heldUntil.remove(ourDid to peerDid)
    }

    /** Drops every session and peer record with [peerDid], a device DID of ours that was removed from the account. */
    suspend fun forgetDevice(peerDid: String) {
        transaction {
            dao.deleteSessionsWith(peerDid)
            dao.deletePeersWith(peerDid)
        }
        initTakenAt.keys.removeAll { it.second == peerDid }
        heldUntil.keys.removeAll { it.second == peerDid }
    }

    // receive

    /**
     * Opens [frame] and journals it, in one transaction: finds the frame in the journal, or
     * decrypts it, stores the session (and the account, for a pre-key message that used a one-time
     * key), pins the peer's identity key when none is pinned, and admits the journal row built from
     * the inner message by [document]. A frame already journaled is never decrypted again.
     *
     * A failed decrypt leaves the session state as it was. It is classified like this: a frame no session opens asks for a reset (`init {failed}`, at most one per peer per
     * ten minutes) unless it predates our newest session or is a duplicate, and a pre-key message
     * under another identity key than the pinned one is refused.
     *
     * @param candidate the journal row the frame would get, with its digest and receive time; its
     *   message id and payload are replaced by the inner message's
     * @param beforeOpen runs inside the transaction, before the frame is opened, and says whether to go on: the list a linked
     *   device's pre-key message carries in band is applied here, so a frame that then fails to open leaves the list as it was.
     *   False drops the frame as [DropReason.RETIRED_DEVICE].
     * @param document the handler document for the inner message
     */
    suspend fun receive(
        frame: RatchetFrame,
        candidate: InboxJournalEntity,
        beforeOpen: suspend () -> Boolean = { true },
        document: (RatchetWire.Inner) -> String,
    ): ReceiveOutcome {
        var made: SessionReady? = null
        val outcome = try {
            transaction {
                val step = receiveLocked(frame, candidate, beforeOpen, document) { made = it }
                // A frame that does not open changes nothing, the list applied before it included
                if (step is Step.Failed) throw Undone(step)
                step
            }
        } catch (e: Undone) {
            e.step
        } catch (e: StackOverflowError) {
            Step.Failed(DropReason.MALFORMED, askReset = false)
        }
        // After the commit: a collector that reads the outbox on the nudge finds the session
        made?.let(ready::tryEmit)
        if (outcome is Step.Done) {
            // A frame from a held pair releases it, once the call is over: what goes back answers that frame
            val pair = frame.ourDid to frame.peerDid
            heldUntil[pair]?.takeIf { it != Long.MAX_VALUE }?.let { release(pair, it) }
            arrivedFrames.tryEmit(SessionReady(frame.ourDid, frame.peerDid))
        }
        if (outcome is Step.Failed) {
            // Only a peer of ours is answered: a frame from a DID we know nothing about must not
            // make this device mint a one-time key and write to an address of the sender's choosing
            if (outcome.askReset && isKnownPeer(frame.ourDid, frame.peerDid)) requestReset(frame.ourDid, frame.peerDid, InitReason.FAILED)
            return ReceiveOutcome.Dropped(outcome.reason)
        }
        return (outcome as Step.Done).outcome
    }

    private class Undone(val step: Step.Failed) : RuntimeException(null, null, false, false)

    /** The plaintext of a frame [openLive] opened was refused: thrown to undo its write. */
    private class Refused : RuntimeException(null, null, false, false)

    private sealed interface Step {
        class Done(val outcome: ReceiveOutcome) : Step

        class Failed(val reason: DropReason, val askReset: Boolean) : Step
    }

    private suspend fun receiveLocked(
        frame: RatchetFrame,
        candidate: InboxJournalEntity,
        beforeOpen: suspend () -> Boolean,
        document: (RatchetWire.Inner) -> String,
        sessionMade: (SessionReady) -> Unit,
    ): Step {
        // A frame the journal has is never decrypted a second time: its key is spent
        if (journal.get(frame.frameDigest) != null) return Step.Done(ReceiveOutcome.Admitted(journal.admit(candidate)))

        if (frame.ct.isEmpty()) return Step.Failed(DropReason.MALFORMED, askReset = false)
        if (!beforeOpen()) return Step.Failed(DropReason.RETIRED_DEVICE, askReset = false)

        val crypto = cryptoProvider.get()
        val sessions = dao.sessionsOf(frame.ourDid, frame.peerDid)
        val peer = dao.getPeer(frame.ourDid, frame.peerDid)

        val opened = try {
            open(crypto, frame, sessions, peer, sessionMade)
        } catch (e: RatchetCryptoException) {
            return failureOf(e.failure, frame, sessions)
        }
        val inner = RatchetWire.parseInner(opened)
        // The mark first: what the sender's return owes them depends on it
        if (inner?.adm == true) directory.namesUsAdmin(frame.ourDid, frame.peerDid)
        noteReturn(frame.ourDid, frame.peerDid, sessions)
        if (inner == null) {
            Logger.w(TAG, "Inner message refused: not a valid message")
            return Step.Failed(DropReason.MALFORMED, askReset = false)
        }
        val row = candidate.copy(messageId = inner.id, payload = document(inner))
        return Step.Done(ReceiveOutcome.Admitted(journal.admit(row)))
    }

    /**
     * Opens [ct], sent by [peerDid] to [ourDid] over a carrier that is not the mediator (a group call's data
     * channel). It stores the session that opened it and returns the plaintext; it returns null for anything else,
     * and then changes nothing: nothing is journaled and no reset is asked for. The carrier is untrusted, so it must
     * not be able to make this device reset a session.
     *
     * The first message of a session that has only sent so far is a pre-key message. It is taken only for a pair whose
     * identity key is already pinned, so that the key of someone else's pseudonym cannot become the pair's.
     *
     * [accept] judges the plaintext in the same write: a refused one leaves no new session, spends no key and moves no
     * session on. With [held] a session made here is held ([isHeld]) and not announced until [releaseHeld] or a frame of
     * the pair releases it, and [held] writes what goes with that in the same write.
     */
    suspend fun openLive(ourDid: String, peerDid: String, ct: ByteArray, accept: (ByteArray) -> Boolean = { true }, held: (suspend (SessionReady) -> Unit)? = null): ByteArray? {
        var created = false
        val opened = try {
            transaction {
                val plain = openOnPair(ourDid, peerDid, ct) { created = true }
                // Thrown, so the write is undone
                if (plain != null && !accept(plain)) throw Refused()
                if (created && held != null) {
                    // Before the commit: nothing may find the session without its hold
                    heldUntil[ourDid to peerDid] = Long.MAX_VALUE
                    held(SessionReady(ourDid, peerDid))
                }
                plain
            }
        } catch (e: Refused) {
            return null
        }
        if (created && held == null) ready.tryEmit(SessionReady(ourDid, peerDid))
        return opened
    }

    private suspend fun openOnPair(ourDid: String, peerDid: String, ct: ByteArray, made: () -> Unit): ByteArray? {
        val crypto = cryptoProvider.get()
        val sessions = dao.sessionsOf(ourDid, peerDid)
        if (crypto.isPreKey(ct)) {
            val peer = dao.getPeer(ourDid, peerDid)
            if (peer?.peerIk == null) return null
            return try {
                val existing = sessions.firstOrNull { it.sessionId == crypto.preKeySessionId(ct) }
                if (existing != null) return decryptOn(crypto, existing, ct)
                acceptPreKey(crypto, RatchetFrame(ourDid, peerDid, emptyList(), ct, "", 0), peer) { made() }
            } catch (e: RatchetCryptoException) {
                null
            }
        }
        for (session in sessions) {
            try {
                return decryptOn(crypto, session, ct)
            } catch (e: RatchetCryptoException) {
                // Not this session's frame, or a spent one: the next session may own it
                if (e.failure == RatchetFailure.DUPLICATE) return null
            }
        }
        return null
    }

    // held pairs

    /**
     * The pairs whose session was made in a group call's room, by the time until which nothing is sealed or served for them:
     * what leaves for such a pair while its seat is new in the room tells the mediator whose seat it is. In memory only, so
     * an app that is killed serves them at its next connect.
     */
    private val heldUntil = ConcurrentHashMap<Pair<String, String>, Long>()

    fun isHeld(ourDid: String, peerDid: String): Boolean = heldUntil[ourDid to peerDid]?.let { now() < it } == true

    /** A call is on: what is held stays held however long it lasts. */
    fun keepHeld() {
        heldUntil.replaceAll { _, _ -> Long.MAX_VALUE }
    }

    /** The call is over: each held pair is released after a random wait of its own. Returns once all the waits are over. */
    suspend fun releaseHeld() = coroutineScope {
        for (pair in heldUntil.keys.toList()) {
            val wait = Random.nextLong(HELD_MIN_MS, HELD_MAX_MS + 1)
            val until = now() + wait
            heldUntil[pair] = until
            launch {
                delay(wait)
                release(pair, until)
            }
        }
    }

    /** Releases [pair] if it is still held until [until], and tells [sessionReady]. */
    private fun release(pair: Pair<String, String>, until: Long) {
        if (heldUntil.remove(pair, until)) ready.tryEmit(SessionReady(pair.first, pair.second, wasHeld = true))
    }

    /** Decrypts [frame] on the right session, stores what changed, and returns the plaintext. */
    private suspend fun open(
        crypto: RatchetCrypto,
        frame: RatchetFrame,
        sessions: List<RatchetSessionEntity>,
        peer: RatchetPeerEntity?,
        sessionMade: (SessionReady) -> Unit,
    ): ByteArray {
        val ct = frame.ct
        if (crypto.isPreKey(ct)) {
            val sessionId = crypto.preKeySessionId(ct)
            val existing = sessions.firstOrNull { it.sessionId == sessionId }
            if (existing != null) return decryptOn(crypto, existing, ct)
            return acceptPreKey(crypto, frame, peer, sessionMade)
        }
        if (sessions.isEmpty()) throw RatchetCryptoException(RatchetFailure.BAD_MAC)
        // A normal message names no session: try each until one opens it. A session that does not
        // own the frame says BadMac or Gap; the one that owns a spent key says Duplicate, and that
        // is conclusive.
        var failure: RatchetCryptoException? = null
        for (session in sessions) {
            try {
                return decryptOn(crypto, session, ct)
            } catch (e: RatchetCryptoException) {
                if (e.failure == RatchetFailure.DUPLICATE) throw e
                failure = worse(failure, e)
            }
        }
        throw failure ?: RatchetCryptoException(RatchetFailure.BAD_MAC)
    }

    /** Tells [directory] when [peerDid] was silent on [sessions], as they were before this frame, for longer than the mediator keeps a frame. */
    private suspend fun noteReturn(ourDid: String, peerDid: String, sessions: List<RatchetSessionEntity>) {
        val previousAt = sessions.maxOfOrNull { it.lastRxAt } ?: return
        if (previousAt > 0 && now() - previousAt >= AppConstants.Group.CATCH_UP_ABSENCE_MS) directory.peerIsBack(ourDid, peerDid, previousAt)
    }

    /**
     * The failure that says more of two sessions' verdicts on one frame: a deterministic one (the
     * frame or a pickle is bad whichever session reads it) over a plain "not this session".
     */
    private fun worse(old: RatchetCryptoException?, new: RatchetCryptoException): RatchetCryptoException {
        if (old == null) return new
        fun rank(f: RatchetFailure) = when (f) {
            RatchetFailure.MALFORMED, RatchetFailure.NON_CONTRIBUTORY_KEY, RatchetFailure.BAD_PICKLE, RatchetFailure.INTERNAL -> 2
            else -> 1
        }
        return if (rank(new.failure) > rank(old.failure)) new else old
    }

    private suspend fun decryptOn(crypto: RatchetCrypto, session: RatchetSessionEntity, ct: ByteArray): ByteArray {
        val decrypted = crypto.decrypt(session.session, ct)
        dao.updateSessionAfterReceive(session.sessionId, decrypted.session, now())
        return decrypted.plaintext
    }

    private suspend fun acceptPreKey(crypto: RatchetCrypto, frame: RatchetFrame, peer: RatchetPeerEntity?, sessionMade: (SessionReady) -> Unit): ByteArray {
        val account = dao.getAccount(frame.ourDid) ?: throw RatchetCryptoException(RatchetFailure.MISSING_ONE_TIME_KEY)
        val spentKey = preKeyOneTimeKey(frame.ct)
        val inbound = crypto.acceptInbound(account.account, peer?.peerIk, frame.ct)
        dao.putAccount(account.copy(account = inbound.account))
        dao.putSession(
            RatchetSessionEntity(
                sessionId = crypto.sessionId(inbound.session),
                ourDid = frame.ourDid,
                peerDid = frame.peerDid,
                session = inbound.session,
                createdAt = now(),
                lastRxAt = now(),
            ),
        )
        dao.trimSessions(frame.ourDid, frame.peerDid, AppConstants.Ratchet.MAX_SESSIONS_PER_PAIR)
        // The first pre-key message under a proven envelope pins the identity key when none is
        // pinned; a pinned one was already enforced by the engine. The side that asked for the
        // reset owes the resend of what the peer may have lost once the answer arrives, and the
        // debt is written with the session.
        val known = peer ?: RatchetPeerEntity(frame.ourDid, frame.peerDid, peerIk = null, lastInitTime = 0, initSentAt = 0)
        dao.putPeer(
            known.copy(
                peerIk = known.peerIk ?: inbound.peerIk,
                resendOwed = known.resendOwed || known.initSentAt > 0L,
            ),
        )
        directory.spareConsumed(frame.ourDid, frame.peerDid, spentKey) { mintBundle(frame.ourDid) }
        sessionMade(SessionReady(frame.ourDid, frame.peerDid))
        return inbound.plaintext
    }

    private suspend fun failureOf(failure: RatchetFailure, frame: RatchetFrame, sessions: List<RatchetSessionEntity>): Step = when (failure) {
        RatchetFailure.DUPLICATE -> Step.Failed(DropReason.DUPLICATE, askReset = false)
        RatchetFailure.MISMATCHED_IDENTITY_KEY -> {
            Logger.w(TAG, "Pre-key message refused: identity key differs from the pinned one")
            Step.Failed(DropReason.MISMATCHED_IDENTITY_KEY, askReset = false)
        }
        RatchetFailure.MALFORMED, RatchetFailure.NON_CONTRIBUTORY_KEY -> Step.Failed(DropReason.MALFORMED, askReset = false)
        RatchetFailure.BAD_PICKLE, RatchetFailure.INTERNAL -> {
            Logger.e(TAG, "Ratchet state does not open: ${failure.name}")
            DiagLog.event(DiagCode.RATCHET_RESET, DiagKey.CAUSE to 1)
            Step.Failed(DropReason.LOCAL_FAULT, askReset = true)
        }
        RatchetFailure.BAD_MAC, RatchetFailure.GAP, RatchetFailure.MISSING_ONE_TIME_KEY -> {
            val newest = sessions.maxOfOrNull { it.createdAt }
            if (newest != null && frame.createdTimeSeconds * MILLIS < newest) {
                Step.Failed(DropReason.STALE, askReset = false)
            } else {
                DiagLog.event(DiagCode.RATCHET_RESET, DiagKey.CAUSE to 0)
                Step.Failed(DropReason.RESET_REQUESTED, askReset = true)
            }
        }
    }

    // init

    /**
     * The `init` envelope to send [peerDid] from [ourDid], or null when the rate limit forbids it:
     * at most one per peer per ten minutes, except `restored`. A new bundle is minted and the send
     * time stored in one transaction.
     */
    suspend fun buildInit(ourDid: String, peerDid: String, reason: InitReason, haveUntil: Long? = null): String? {
        val t = now()
        // A restore tells every peer once, whatever was sent before; every other reason is limited
        val limited = reason != InitReason.RESTORED
        val bundle = transaction {
            // A record written for a removed device would make it a known peer again
            if (directory.isRetired(peerDid)) return@transaction null
            val peer = dao.getPeer(ourDid, peerDid)
            if (limited && peer != null && t - peer.initSentAt < AppConstants.Ratchet.INIT_FAILED_MIN_INTERVAL_MS) return@transaction null
            val minted = mintBundle(ourDid)
            dao.putPeer(peer?.copy(initSentAt = t) ?: RatchetPeerEntity(ourDid, peerDid, peerIk = null, lastInitTime = 0, initSentAt = t))
            minted
        } ?: return null
        val body = bundle.encoded().put("reason", reason.wire)
        directory.ownList(ourDid)?.let { RatchetWire.putDevicesOfInit(body, it) }
        if (haveUntil != null) body.put("have_until", haveUntil)
        return JSONObject()
            .put("id", java.util.UUID.randomUUID().toString())
            .put("type", RatchetWire.TYPE_INIT)
            .put("body", body)
            .toString()
    }

    /**
     * Whether the pair has no session and has not been asked for one in the last [minInterval] ms:
     * what the restore pass sends an `init {restored}` for.
     */
    suspend fun needsSession(ourDid: String, peerDid: String, minInterval: Long = AppConstants.Ratchet.INIT_FAILED_MIN_INTERVAL_MS): Boolean {
        if (hasSession(ourDid, peerDid)) return false
        val peer = dao.getPeer(ourDid, peerDid) ?: return true
        return now() - peer.initSentAt >= minInterval
    }

    /** An `init` minted for the pair never left: the next pass may send another at once. */
    suspend fun initNotSent(ourDid: String, peerDid: String) {
        transaction {
            val peer = dao.getPeer(ourDid, peerDid) ?: return@transaction
            dao.putPeer(peer.copy(initSentAt = 0))
        }
    }

    /**
     * Asks the peer for a new session; best effort, rate-limited by [buildInit].
     *
     * The reason follows from what this device holds, not from what asked: a `failed` for a pair
     * this device has no record of at all (no `init` sent, none taken, no session, no pinned key)
     * is a `restored`, because the conversation tables came back from a backup and the ratchet's
     * did not. A `restored` carries `have_until`, the time of the newest message the archive held,
     * which tells the peer to resend everything newer than that as well; [haveUntil] defaults to the
     * directory's, which is the same value on every connect.
     */
    suspend fun requestReset(ourDid: String, peerDid: String, reason: InitReason, haveUntil: Long? = null) {
        val effective = if (reason == InitReason.FAILED && dao.getPeer(ourDid, peerDid) == null) InitReason.RESTORED else reason
        val until = if (effective == InitReason.RESTORED) haveUntil ?: directory.haveUntil() else haveUntil
        initSender.get().send(ourDid, peerDid, effective, until)
    }

    /**
     * What sessions still owe their peers, for the pairs that have a session: read at each connect,
     * so a nudge ([sessionReady]) that was missed, or a process that died between the commit and the
     * work, loses nothing.
     */
    suspend fun owedWork(): List<OwedWork> = dao.peersWithOwedWork()
        .filter { dao.sessionCount(it.ourDid, it.peerDid) > 0 }
        .map { OwedWork(it.ourDid, it.peerDid, it.helloOwed, it.resendOwed, it.resendHaveUntil) }

    /** What [ourDid]'s session with [peerDid] owes now, or null when nothing. */
    suspend fun owedOf(ourDid: String, peerDid: String): OwedWork? {
        val peer = dao.getPeer(ourDid, peerDid) ?: return null
        if (!peer.helloOwed && !peer.resendOwed) return null
        return OwedWork(ourDid, peerDid, peer.helloOwed, peer.resendOwed, peer.resendHaveUntil)
    }

    /**
     * Owes [peerDid] a resend of what [ourDid] sent it and has no delivery for: after a rebind the peer
     * dropped what we sent from the old DID in between, and the session to the new DID carries it again.
     */
    suspend fun oweResend(ourDid: String, peerDid: String) {
        if (dao.oweResend(ourDid, peerDid) > 0) ready.tryEmit(SessionReady(ourDid, peerDid))
    }

    /** The resend owed to [peerDid] has run. */
    suspend fun resendDone(ourDid: String, peerDid: String) {
        dao.clearResendOwed(ourDid, peerDid)
    }

    /** The first frame owed to [peerDid] was acknowledged by the mediator. */
    suspend fun helloDone(ourDid: String, peerDid: String) {
        dao.clearHelloOwed(ourDid, peerDid)
    }

    /**
     * Applies an `init` from [peerDid] to [ourDid]: the sender has to be a peer of ours, its outer
     * `created_time` newer than the last `init` taken from it and under 30 days old. Every older
     * session of the pair goes, the bundle's identity key is pinned, and an outbound session is
     * made, so our next frame is a pre-key message. An `init` from the pinned DID is taken silently
     * whatever its reason, with no notification. One that pins another identity key than the held
     * one, whatever its reason, is reported ([InitOutcome.ACCEPTED_NEW_DEVICE]) and [onNewDevice]
     * runs in the transaction that swaps the key, so the chat's line and its verified flag cannot
     * be lost to a crash between the two. The resend and its `have_until` are owed to a `restored`
     * init, and to a `failed` one on the key already held, never to a `failed` one with a new key.
     *
     * At most one `init` is taken from a peer in ten minutes ([AppConstants.Ratchet.INIT_FAILED_MIN_INTERVAL_MS]),
     * whatever its reason, so a peer cannot make the device replace sessions and resend history
     * without end; an honest sender keeps the same limit, and the refused one is asked for again by
     * its next undecryptable frame.
     *
     * An `init` from a group DID no roster lists yet is held ([recheckHeldInits]).
     *
     * One sender that is not a peer is let in: the DID the contact of a direct chat had before its last move, with reason
     * `restored` and a `created_time` after that move. Its device came back from a backup older than the move. The pair
     * and the chat go back to that DID in the same transaction ([InitOutcome.ACCEPTED_FORMER_DID]), and it counts as a new
     * device whatever its key: it is owed the first frame and no history. It stays refused while another chat or a group
     * member holds that DID.
     *
     * [onNewDevice] runs in that transaction, with the move that is taken back when one is.
     */
    suspend fun acceptInit(
        ourDid: String,
        peerDid: String,
        createdTimeSeconds: Long?,
        body: JSONObject?,
        onNewDevice: suspend (devices: ByteArray?, movedBack: RatchetPeerDirectory.MovedPeer?) -> Unit = { _, _ -> },
    ): InitOutcome {
        if (createdTimeSeconds == null || body == null) return InitOutcome.REFUSED_MALFORMED
        val bundle = PeerBundle.decode(body) ?: return InitOutcome.REFUSED_MALFORMED
        val reason = InitReason.of(body.optString("reason", null)) ?: return InitOutcome.REFUSED_MALFORMED
        val t = now()
        if (createdTimeSeconds * MILLIS < t - AppConstants.Ratchet.INIT_MAX_AGE_MS) return InitOutcome.REFUSED_STALE

        // A `restored` is judged by the chats and groups alone: a send that held the former DID across the contact's move
        // leaves a row under it, which would pass for a peer
        val known = if (reason == InitReason.RESTORED) directory.isKnownPeer(ourDid, peerDid) else isKnownPeer(ourDid, peerDid)
        val moved = if (known || reason != InitReason.RESTORED) null else directory.movedFrom(ourDid, peerDid)
        if (!known && moved == null) {
            if (directory.isOurGroupDid(ourDid)) {
                hold(HeldInit(ourDid, peerDid, createdTimeSeconds, body, t))
                return InitOutcome.HELD
            }
            return InitOutcome.REFUSED_UNKNOWN_PEER
        }
        if (moved != null && createdTimeSeconds * MILLIS <= moved.until) return InitOutcome.REFUSED_STALE

        var newDevice = false
        var limited = false
        var removed = false
        val accepted = try {
            transaction {
                // Asked again inside the write: a removal can have run since the sender was judged a peer
                if (directory.isRetired(peerDid)) {
                    removed = true
                    return@transaction false
                }
                val peer = dao.getPeer(ourDid, peerDid)
                if (peer != null && createdTimeSeconds <= peer.lastInitTime) return@transaction false
                if (moved != null && directory.movedFrom(ourDid, peerDid) != moved) return@transaction false
                val taken = listOfNotNull(peerDid, moved?.peerDid).mapNotNull { initTakenAt[ourDid to it] }.maxOrNull()
                if (taken != null && t - taken < AppConstants.Ratchet.INIT_FAILED_MIN_INTERVAL_MS) {
                    limited = true
                    return@transaction false
                }
                // Whatever the reason: a key that differs from the pinned one is another device
                newDevice = moved != null || peer?.peerIk?.contentEquals(bundle.ik) == false
                if (moved != null) {
                    // What is left under the former DID goes as well, so nothing it owed reaches the new device
                    for (did in listOf(moved.peerDid, peerDid)) {
                        dao.deleteSessionsOf(ourDid, did)
                        dao.deletePeer(ourDid, did)
                    }
                    directory.moveBack(moved, peerDid)
                }
                noteReturn(ourDid, peerDid, dao.sessionsOf(ourDid, peerDid))
                // Owed from the moment the session exists: a first frame, so the sender of the init has a
                // session even when we have nothing to send it. The resend, and the cut-off the sender names,
                // only for an init that cannot be a stranger's: `restored`, or `failed` on the key we hold. A chat
                // that moved back is owed none: it is another device
                val owed = Owed(
                    hello = true,
                    resend = moved == null && (reason == InitReason.RESTORED || (reason == InitReason.FAILED && !newDevice)),
                    haveUntil = if (reason == InitReason.RESTORED && body.has("have_until")) body.optLong("have_until") else null,
                )
                makeOutbound(ourDid, peerDid, bundle, replace = true, lastInitTime = createdTimeSeconds, owed = owed)
                if (newDevice) onNewDevice(RatchetWire.devicesOfInit(body), moved)
                true
            }
        } catch (e: RatchetCryptoException) {
            // The engine refuses this bundle (an invalid ML-KEM key, a low-order point): the same init
            // is refused again, so it is dropped once and not redelivered
            if (!e.refusesBundle()) throw e
            return InitOutcome.REFUSED_MALFORMED
        }
        if (removed) return InitOutcome.REFUSED_UNKNOWN_PEER
        if (!accepted) return if (limited) InitOutcome.REFUSED_RATE_LIMITED else InitOutcome.REFUSED_STALE
        initTakenAt[ourDid to peerDid] = t
        ready.tryEmit(SessionReady(ourDid, peerDid))
        return when {
            moved != null -> InitOutcome.ACCEPTED_FORMER_DID
            newDevice -> InitOutcome.ACCEPTED_NEW_DEVICE
            else -> InitOutcome.ACCEPTED
        }
    }

    /** Whether our [ourDid] records [peerDid] as its group's admin; false for a DID that is no group DID of ours. */
    suspend fun recordsAsAdmin(ourDid: String, peerDid: String): Boolean = directory.recordsAsAdmin(ourDid, peerDid)

    private suspend fun isKnownPeer(ourDid: String, peerDid: String): Boolean = dao.getPeer(ourDid, peerDid) != null || directory.isKnownPeer(ourDid, peerDid)

    private fun hold(init: HeldInit) {
        synchronized(heldInits) {
            val cutoff = now() - AppConstants.Ratchet.HELD_INIT_TTL_MS
            while (heldInits.isNotEmpty() && heldInits.first.heldAt < cutoff) heldInits.removeFirst()
            if (heldInits.size >= AppConstants.Ratchet.MAX_HELD_INITS) heldInits.removeFirst()
            heldInits.addLast(init)
        }
    }

    /**
     * Re-checks the held `init`s of group DID [ourDid] after a roster was written: each whose sender
     * is a member now is applied, the rest stay until they expire. Held `init`s are in memory only;
     * a lost one is asked for again by the peer's next undecryptable frame.
     */
    suspend fun recheckHeldInits(ourDid: String) {
        val candidates = synchronized(heldInits) {
            val cutoff = now() - AppConstants.Ratchet.HELD_INIT_TTL_MS
            heldInits.removeAll { it.heldAt < cutoff }
            heldInits.filter { it.ourDid == ourDid }
        }
        for (held in candidates) {
            if (!directory.isKnownPeer(held.ourDid, held.peerDid)) continue
            synchronized(heldInits) { heldInits.remove(held) }
            acceptInit(held.ourDid, held.peerDid, held.createdTime, held.body)
        }
    }

    private companion object {
        const val TAG = "RatchetService"
        const val MILLIS = 1_000L

        /** A roster of a full group makes up to 99 sessions at once. */
        const val READY_BUFFER = 256

        /** The wait after a call before what is owed to a pair made in its room may leave. */
        const val HELD_MIN_MS = 30_000L
        const val HELD_MAX_MS = 300_000L
    }
}
