package com.nyx.nyxchat.data.whistle

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.local.database.dao.MailboxDao
import com.nyx.nyxchat.data.local.database.dao.MailboxWakeRow
import com.nyx.nyxchat.data.local.database.dao.StartedDownload
import com.nyx.nyxchat.data.local.database.endOnLock
import com.nyx.nyxchat.data.local.database.entity.MailboxEntity
import com.nyx.nyxchat.data.navia.NaviaClosedException
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.whistle.MailboxDids
import com.nyx.nyxchat.utils.Base64Url
import kotlinx.coroutines.flow.Flow
import java.security.SecureRandom
import java.util.Random
import javax.inject.Inject
import javax.inject.Singleton

/** Where a mailbox stands: made but not yet registered with the mediator, in use, or being closed. */
enum class MailboxState { PREPARING, ACTIVE, CLOSING }

/**
 * The registry of mailboxes: Navia's `mailbox_accounts` category tells a mailbox DID from every
 * other ([NaviaManager.isMailboxDid]), and the `mailboxes` table holds what each one needs to
 * connect. Both are written before a DID is handed out, so a DID that exists is never unrecorded.
 *
 * The table is read through [dagger.Lazy]: building the registry builds no database, as the
 * key-free process start needs.
 */
@Singleton
class MailboxRegistry internal constructor(
    private val navia: NaviaManager,
    private val dao: dagger.Lazy<MailboxDao>,
    private val random: Random,
) : LinkAccount,
    MailboxDids {

    @Inject
    constructor(navia: NaviaManager, dao: dagger.Lazy<MailboxDao>) : this(navia, dao, SecureRandom())

    override val kind: LinkKind = LinkKind.MAILBOX

    /**
     * Makes a mailbox DID for [conversation] (null for an invite that has no chat yet) and records
     * it with a fresh wake key. A mailbox that takes a chat over from [replaces] is recorded as doing so, so a
     * process that dies before the rebind is sent leaves a row the rebind pass still finds.
     *
     * @throws com.nyx.nyxchat.data.navia.NaviaClosedException when Navia is closed
     */
    suspend fun mint(serviceEndpoint: String, routingKeys: List<String>, conversation: String?, replaces: String? = null): String {
        val did = navia.generateMailboxDid(serviceEndpoint, routingKeys)
        val wakeKey = ByteArray(AppConstants.Mailbox.WAKE_KEY_BYTES).also(random::nextBytes)
        dao.get().insert(
            MailboxEntity(
                did = did,
                conversation = conversation,
                wakeKey = Base64Url.encode(wakeKey),
                state = MailboxState.PREPARING.name,
                replaces = replaces,
                gen = random.nextInt(INITIAL_GEN_BOUND),
            ),
        )
        return did
    }

    suspend fun all(): List<MailboxEntity> = dao.get().all()

    fun observeWake(): Flow<List<MailboxWakeRow>> = dao.get().observeWake().endOnLock()

    suspend fun conversationOf(did: String): String? = dao.get().get(did)?.conversation

    suspend fun wakeKeyOf(did: String): String? = dao.get().get(did)?.wakeKey

    suspend fun byWakeKey(wakeKey: String): MailboxEntity? = dao.get().byWakeKey(wakeKey)

    suspend fun forConversation(conversation: String): MailboxEntity? = dao.get().forConversation(conversation).firstOrNull()

    suspend fun bindConversation(did: String, conversation: String) = dao.get().bindConversation(did, conversation)

    suspend fun setState(did: String, state: MailboxState) = dao.get().setState(did, state.name)

    suspend fun markClosing(did: String, dueAt: Long) = dao.get().markClosing(did, dueAt)

    /** Deletes the row. The DID is remembered as gone for this process, so no link is dialled for it again ([isGone]). */
    suspend fun remove(did: String) {
        dao.get().delete(did)
        gone.add(did)
    }

    /** Whether the row of [did] was deleted in this process: a closed mailbox must not dial again and be re-admitted as a new account. */
    fun isGone(did: String): Boolean = did in gone

    private val gone: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** The mailboxes that took a chat over from another DID and have not closed it yet. */
    suspend fun rebinding(): List<MailboxEntity> = dao.get().rebinding()

    suspend fun markRebindSent(did: String, replaces: String, sentAt: Long) = dao.get().markRebindSent(did, replaces, sentAt)

    suspend fun markRebindConfirmed(did: String, at: Long, closeAt: Long) = dao.get().markRebindConfirmed(did, at, closeAt)

    suspend fun clearRebind(did: String) = dao.get().clearRebind(did)

    /** Whether the contact of [conversation] did not follow its move ([quietMoves]). */
    suspend fun setQuietMove(conversation: String, quiet: Boolean) = if (quiet) dao.get().markQuietMove(conversation) else dao.get().clearQuietMove(conversation)

    /** The chats whose contact did not follow their move: no answer for two weeks, or a refusal of the last attempt. */
    suspend fun quietMoves(): Set<String> = dao.get().quietMoves().toSet()

    /** The mailboxes that hold something the person did and have not authenticated since ([MailboxDao.owing]). */
    suspend fun owing(now: Long, held: suspend (StartedDownload) -> Boolean = { false }): Set<String> = dao.get().owing(now).toSet() + dao.get().startedDownloads(now).filterNot { held(it) }.map { it.did }

    suspend fun owesSync(did: String): Boolean = dao.get().owesSync(did)

    suspend fun setOwedTell(conversation: String, owed: Boolean) = if (owed) dao.get().markOwedTell(conversation) else dao.get().clearOwedTell(conversation)

    suspend fun owesTell(conversation: String): Boolean = dao.get().owesTell(conversation)

    suspend fun setCloseAt(did: String, at: Long) = dao.get().setCloseAt(did, at)

    /** Records that [did] moves its chat back to [movesTo]; false when the row is no active mailbox free of a move. */
    suspend fun startMoveBack(did: String, movesTo: String): Boolean = dao.get().startMoveBack(did, movesTo) > 0

    suspend fun markBackSent(did: String, sentAt: Long) = dao.get().markBackSent(did, sentAt)

    suspend fun clearMoveBack(did: String) = dao.get().clearMoveBack(did)

    suspend fun closeMovedBack(did: String, dueAt: Long) = dao.get().closeMovedBack(did, dueAt)

    override suspend fun movingBack(): List<String> = dao.get().movingBackDids()

    override suspend fun pendingOldOf(did: String): String? = dao.get().pendingOldOf(did)

    /** A row, or Navia's durable `mailbox_accounts` entry, which [remove] never deletes: a forgotten mailbox DID stays one. */
    override suspend fun isMailbox(did: String): Boolean = dao.get().get(did) != null || recordedInNavia(did)

    /** A row or Navia's record says mailbox; so does a closed Navia with no row, which cannot say it is not one. */
    override suspend fun isMailboxOrUnknown(did: String): Boolean {
        if (dao.get().get(did) != null) return true
        return try {
            navia.isMailboxDidIfOpen(did)
        } catch (e: NaviaClosedException) {
            true
        }
    }

    override suspend fun isClosed(did: String): Boolean = dao.get().get(did) == null && recordedInNavia(did)

    /** Whether the table still has a row for [did]. */
    suspend fun has(did: String): Boolean = dao.get().get(did) != null

    override suspend fun withoutMailboxes(dids: List<String>): List<String> {
        val rows = dao.get().allDids().toSet()
        return dids.filter { it !in rows && !recordedInNavia(it) }
    }

    /** Navia closed means no frame can be packed either, so the rows alone answer then. */
    private suspend fun recordedInNavia(did: String): Boolean = try {
        navia.isMailboxDidIfOpen(did)
    } catch (e: NaviaClosedException) {
        false
    }

    override suspend fun hasAny(): Boolean = dao.get().allDids().isNotEmpty()

    override suspend fun anyRebinding(): Boolean = dao.get().rebinding().isNotEmpty()

    suspend fun markTraffic(did: String, at: Long) = dao.get().markTraffic(did, at)

    override suspend fun established(did: String): Boolean = dao.get().get(did)?.established == true

    override suspend fun setEstablished(did: String, established: Boolean) {
        if (established) dao.get().markAuthenticated(did, System.currentTimeMillis()) else dao.get().setEstablished(did, false)
    }

    override suspend fun gen(did: String): Int? = dao.get().get(did)?.gen

    private companion object {
        /** A new mailbox's restore count starts below this, so that no two mailboxes of one phone share it. */
        const val INITIAL_GEN_BOUND = 32_768
    }
}
