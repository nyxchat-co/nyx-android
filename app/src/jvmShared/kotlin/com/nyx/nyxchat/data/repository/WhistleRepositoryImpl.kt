package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.data.local.database.dao.MessageDao
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.local.database.mapper.MessageMapper
import com.nyx.nyxchat.data.navia.NaviaClosedException
import com.nyx.nyxchat.data.navia.WireLimits
import com.nyx.nyxchat.data.whistle.WhistleWire
import com.nyx.nyxchat.domain.attachment.repository.WhistleAttachmentsRepository
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.Message
import com.nyx.nyxchat.domain.model.MessageStatus
import com.nyx.nyxchat.domain.model.MessageType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.ratchet.RatchetSessions
import com.nyx.nyxchat.domain.repository.MediatorDidRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.repository.NaviaRepository
import com.nyx.nyxchat.domain.repository.UserRepository
import com.nyx.nyxchat.domain.websocket.model.AckResult
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.domain.whistle.MailboxReach
import com.nyx.nyxchat.domain.whistle.MailboxRetries
import com.nyx.nyxchat.domain.whistle.model.LinkedWhistle
import com.nyx.nyxchat.domain.whistle.model.Organization
import com.nyx.nyxchat.domain.whistle.model.WhistleCloseReason
import com.nyx.nyxchat.domain.whistle.model.WhistleInboundResult
import com.nyx.nyxchat.domain.whistle.model.WhistleOpenResend
import com.nyx.nyxchat.domain.whistle.repository.OrgDirectoryRepository
import com.nyx.nyxchat.domain.whistle.repository.WhistleRepository
import com.nyx.nyxchat.utils.PeerDid
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Source side of the whistle handshake (`docs/protocols/whistles.md`, "Handshake messages").
 *
 * A whistle is an ordinary pairwise DIDComm chat with a three-message handshake in front of it.
 * Everything that makes it *anonymous* happens here and nowhere else:
 *
 * - **A fresh DID per whistle.** Two whistles to the same organisation are unlinkable to that
 *   organisation because neither the DID nor anything in the body is reused.
 * - **No identity in the body.** `whistle-open` carries the organisation id, a nonce, the protocol
 *   version and the user's text. No display name, no timestamp, no
 *   device information — an app-supplied clock is itself a fingerprint. The user's own display
 *   name is written to the local participant row and never leaves the device.
 * - **A nonce the organisation has to echo.** Anyone who learns a source's whistle DID could
 *   otherwise send an accept and hijack the thread.
 *
 * - **A whistle account of its own.** The DID is minted as a whistle account
 *   ([NaviaRepository.generateWhistleDID]) and every frame from it leaves on the whistle's own
 *   onion link ([WhistleWire]), authenticated as that DID over Tor. It is never advertised, never
 *   registered for push and never sent on the main socket, so the mediator sees no tie between it
 *   and the account's DID (`docs/protocols/whistles.md`, "Handshake messages").
 *
 * Nothing here waits for Tor but the directory check. Opening a whistle writes the record, the
 * conversation and the first message and wakes the link; the open and the queue leave when the link
 * is authenticated ([onLinkUp]), so a whistle written with Tor not ready stays `SENDING` for the
 * link. The directory check that precedes an open goes through the directory's own Tor transport
 * ([OrgDirectoryRepository.getOrganization]), which waits for Tor, so the mediator does not see the
 * organisation asked for next to the address the whistle's link then connects from.
 */
@Singleton
class WhistleRepositoryImpl @Inject constructor(
    internal val orgDirectoryRepository: OrgDirectoryRepository,
    internal val naviaRepository: NaviaRepository,
    internal val whistleWire: WhistleWire,
    private val messageRepository: MessageRepository,
    internal val conversationDao: ConversationDao,
    internal val messageDao: MessageDao,
    internal val groupMemberDao: GroupMemberDao,
    private val userRepository: UserRepository,
    internal val whistleAttachments: WhistleAttachmentsRepository,
    private val mediatorOrigin: MediatorOriginConfig,
    private val mediatorDidRepository: MediatorDidRepository,
    private val ratchetSessions: dagger.Lazy<RatchetSessions>,
    private val retries: dagger.Lazy<MailboxRetries>,
) : WhistleRepository {

    internal val pendingStore = PendingWhistleStore(naviaRepository)

    /**
     * Serialises [onLinkUp]: a link that authenticates while an earlier pass still runs would send
     * the open twice.
     */
    private val linkUpMutex = Mutex()

    /** Cues each change of a whistle's `busy` state, so [busyRetryAt] re-reads the record. */
    private val busyChanges = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    override suspend fun openWhistle(
        orgId: String,
        expectedDid: String,
        firstMessage: String,
    ): Result<String> {
        // The text leaves without U+0000 (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"): the gateway drops an `open`
        // whose text carries one, and the whistle would sit PENDING with no accept ever coming.
        // Stripped once here so the stored first message is exactly what the organisation reads.
        // Text made of U+0000 and whitespace alone is refused before anything is minted, the way
        // the use case refuses blank text: the gateway refuses an empty `text` as well.
        val text = WireLimits.withoutNul(firstMessage)
        if (text.isBlank()) {
            return Result.Error(AppError.ValidationError("First message is required"))
        }
        return checkDirectoryAndOpen(orgId, expectedDid, text)
    }

    private suspend fun checkDirectoryAndOpen(
        orgId: String,
        expectedDid: String,
        firstMessage: String,
    ): Result<String> = try {
        // The organisation has to be verified and open *right now*. A cached entry says
        // what was true when the list was fetched; this call is what stops a whistle going to an
        // organisation that has been suspended since (`docs/protocols/whistles.md`, "Signed directory").
        when (val organization = orgDirectoryRepository.getOrganization(orgId)) {
            is Result.Error -> organization
            is Result.Loading -> Result.Error(AppError.DirectoryUnavailable("Unexpected loading state"))
            is Result.Success -> {
                val fresh = organization.data
                when {
                    // The DID the user decided to trust has to be the DID we are about to encrypt
                    // for. Without this, a mediator that can serve a validly signed newer document
                    // could swap the opener DID between the moment the user read the entry and the
                    // moment they hit send, and the first message - the one most likely to name
                    // names - would be encrypted for whoever it chose. Refused with its own error
                    // rather than a signature or network one: the document did verify, so the
                    // screen must not call it unverified, and the user has to re-read the fresh
                    // entry before deciding again.
                    fresh.did != expectedDid -> {
                        Logger.security(TAG, "Refused a whistle: the directory entry changed its DID before opening")
                        Result.Error(AppError.DirectoryEntryChanged("Organisation DID changed since the entry was read"))
                    }

                    !fresh.active -> {
                        Logger.d(TAG, "Organisation is not accepting whistles")
                        Result.Error(AppError.OrganizationInactive())
                    }

                    else -> openVerifiedWhistle(fresh, firstMessage)
                }
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.e(TAG, "Could not open a whistle: ${e.javaClass.simpleName}")
        Result.Error(AppError.MessageError("Could not open the whistle"))
    }

    /**
     * Mints the whistle account, records the pending state and the conversation with the first
     * message, and wakes the whistle's link. Nothing is sent here and nothing waits for the network:
     * the open leaves from [onLinkUp] once the link is authenticated, so a whistle written while
     * Tor is not ready is the same write, and the first message shows `SENDING` until then.
     *
     * The order matters: the pending record is written before the conversation and the conversation
     * before the wake, because the accept is validated against the record and a delivery can beat
     * the local bookkeeping; a failure after the record rolls it back.
     */
    private suspend fun openVerifiedWhistle(
        organization: Organization,
        firstMessage: String,
    ): Result<String> {
        // The same service endpoint the invite and group pairwise DIDs use: the mediator's own origin
        val serviceEndpoint = mediatorOrigin.origin
            ?: return Result.Error(AppError.GeneralError("Mediator origin is not configured"))
        val whistleDid = when (
            val generated = naviaRepository.generateWhistleDID(
                serviceEndpoint = serviceEndpoint,
                routingKeys = listOf(BuildConfig.FIXED_MEDIATOR_DID),
            )
        ) {
            is Result.Success -> generated.data
            is Result.Error -> return Result.Error(AppError.CryptoError("Could not generate a whistle DID"))
            is Result.Loading -> return Result.Error(AppError.GeneralError("Unexpected loading state"))
        }

        val nonce = generateNonce()
        val conversationId = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()

        // The open's id is minted once and kept in the record: every send of it uses the same id,
        // so the mediator and the gateway see one open sent more than once, not several.
        val openId = UUID.randomUUID().toString()
        val stored = pendingStore.store(
            nonce = nonce,
            pending = PendingWhistle(
                whistleDid = whistleDid,
                orgId = organization.id,
                openerDid = organization.did,
                conversationId = conversationId,
                createdAt = now,
                openId = openId,
                openConfirmed = false,
                openAttempts = 0,
                openLastAttemptAt = 0L,
                openGivenUp = false,
            ),
        )
        if (!stored) {
            return Result.Error(AppError.DatabaseError("Could not record the pending whistle"))
        }

        // The conversation exists before the send so the message has somewhere to land and the
        // user sees the thread whether or not the link ever comes up.
        val conversation = buildConversation(
            conversationId = conversationId,
            organization = organization,
            whistleDid = whistleDid,
            createdAt = now,
        )
        try {
            messageRepository.createConversation(conversation)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            pendingStore.delete(nonce)
            return Result.Error(AppError.DatabaseError("Could not create the whistle conversation"))
        }

        // The open carries no text (`docs/protocols/whistles.md`, "Handshake messages"), so this row is the first
        // message waiting in the queue: `SENDING` until the accept names the thread DID, then it
        // goes to that DID with the rest of the queue ([MessageRepository.flushWhistleQueue]).
        // The first message keeps its own id, so the id that later reaches the organisation as a
        // basic message was never seen on the opener DID. Stored before the link is woken, so an
        // accept that beats this write still finds the row to flush.
        val firstMessageId = UUID.randomUUID().toString()
        try {
            storeMessage(
                messageId = firstMessageId,
                wireId = firstMessageId,
                conversationId = conversationId,
                senderDid = whistleDid,
                content = firstMessage,
                status = MessageStatus.SENDING,
                timestamp = now,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            rollBack(conversationId, nonce)
            return Result.Error(AppError.DatabaseError("Could not store the first message"))
        }

        whistleWire.wake(whistleDid)
        Logger.i(TAG, "Whistle opened")
        return Result.Success(conversationId)
    }

    // the link

    /**
     * The whistle [whistleDid]'s link is authenticated: sends what the whistle owes. Its open, if
     * the mediator has not confirmed it (or a `busy` answer's wait is over), and, for an accepted
     * whistle, what failed and the queue of messages and the replies waiting for the link, and what the ratchet
     * sessions of the account owe (the first frame of a session and the resend after a rebind), which
     * the main socket's pass does not reach when it is down. Never throws except to propagate
     * cancellation.
     */
    override suspend fun onLinkUp(whistleDid: String) {
        try {
            linkUpMutex.withLock {
                pendingStore.sweepExpired()
                pendingStore.nonceOfWhistleDid(whistleDid)?.let { sendOwedOpen(it) }
            }
            // No pass of the main connection takes these up: they go again behind this link and no other
            withContext(MailboxReach(whistleDid)) { retries.get().fromMailbox(whistleDid) }
            linkUpMutex.withLock {
                findWhistleByParticipant(whistleDid)?.takeIf { it.status == ConversationStatus.ACTIVE }?.let { flushQueue(it.id, includeFailed = false) }
            }
            // Outside the lock: the first frame waits for the mediator's answer, and no other pass needs to wait for it
            ratchetSessions.get().serveAccount(whistleDid)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "A whistle link could not send what it owed: ${e.javaClass.simpleName}")
        }
    }

    /** Sends the open of the record under [nonce] when it is owed: unconfirmed, or answered `busy` and the wait is over. */
    private suspend fun sendOwedOpen(nonce: String) {
        val pending = pendingStore.read(nonce) ?: return
        if (pending.openId == null || !isPendingWhistleConversation(pending.conversationId)) return
        val now = System.currentTimeMillis()
        val busyResend = pending.openConfirmed && pending.busyUntilAt > 0L && pending.busyResends < AppConstants.Whistle.BUSY_MAX_RESENDS
        if (busyResend && pending.busyUntilAt > now) {
            // Answered busy and not yet due: the link may go idle, and wakes again when the wait ends
            whistleWire.wakeAfter(pending.whistleDid, pending.busyUntilAt - now)
            return
        }
        if (busyResend) {
            val counted = pendingStore.change(nonce) { it.copy(busyUntilAt = 0L, busyResends = it.busyResends + 1, openLastAttemptAt = now) } ?: return
            if (sendOpen(nonce, counted) != OpenSend.CONFIRMED) {
                // Owed again at the next link-up; the resends are bounded
                pendingStore.change(nonce) { it.copy(busyUntilAt = now) }
                notifyBusyChange()
            } else {
                whistleWire.holdFor(pending.whistleDid, AppConstants.Whistle.ACCEPT_HOLD_MS)
                notifyBusyChange()
            }
            return
        }
        if (pending.openConfirmed || pending.openGivenUp) return
        val sinceLast = now - pending.openLastAttemptAt
        if (sinceLast < AppConstants.Whistle.OPEN_MIN_GAP_MS) {
            whistleWire.wakeAfter(pending.whistleDid, AppConstants.Whistle.OPEN_MIN_GAP_MS - sinceLast)
            return
        }
        // Counted before the send, so an attempt a crash cuts short still counts
        val counted = pendingStore.change(nonce) { it.copy(openAttempts = it.openAttempts + 1, openLastAttemptAt = now) } ?: return
        when (sendOpen(nonce, counted)) {
            OpenSend.CONFIRMED -> {
                pendingStore.markOpenConfirmed(nonce)
                whistleWire.holdFor(pending.whistleDid, AppConstants.Whistle.ACCEPT_HOLD_MS)
                Logger.i(TAG, "A whistle open was confirmed")
            }
            OpenSend.NOT_CONNECTED -> {
                // The link dropped before the mediator answered: not an attempt, the link redials
                pendingStore.change(nonce) { it.copy(openAttempts = (it.openAttempts - 1).coerceAtLeast(0), openLastAttemptAt = pending.openLastAttemptAt) }
            }
            OpenSend.UNCONFIRMED, OpenSend.REFUSED -> {
                if (counted.openAttempts >= AppConstants.Whistle.OPEN_MAX_ATTEMPTS) {
                    giveUpOpen(nonce, counted)
                } else {
                    whistleWire.wakeAfter(pending.whistleDid, AppConstants.Whistle.OPEN_MIN_GAP_MS)
                }
            }
        }
    }

    override suspend fun linkedWhistles(): List<LinkedWhistle> {
        pendingStore.sweepExpired()
        val withRecord = pendingStore.whistleDids().toSet()
        return conversationDao.getConversationsByType(ConversationType.WHISTLE.name)
            .map { ConversationMapper.toDomainModel(it) }
            .mapNotNull { conversation ->
                val own = conversation.participants.firstOrNull { it.isCurrentUser }?.userId ?: return@mapNotNull null
                val linked = when (conversation.status) {
                    ConversationStatus.ACTIVE -> true
                    // A pending whistle waits for its accept for as long as its record lives; a closed
                    // one with a record still waits for it, to tell the organisation
                    ConversationStatus.PENDING, ConversationStatus.CLOSED -> own in withRecord
                }
                if (linked) LinkedWhistle(whistleDid = own, conversationId = conversation.id) else null
            }
    }

    /** Cues [busyRetryAt] to read the record again. */
    internal fun notifyBusyChange() {
        busyChanges.tryEmit(Unit)
    }

    override fun busyRetryAt(conversationId: String): Flow<Long?> = flow {
        emit(busyRetryAtNow(conversationId))
        emitAll(busyChanges.map { busyRetryAtNow(conversationId) })
    }

    /** The time (epoch ms) the open of [conversationId] may be sent again after a `busy` answer, or null when it is not waiting on one. */
    private suspend fun busyRetryAtNow(conversationId: String): Long? = try {
        val nonce = pendingStore.nonceOfConversation(conversationId)
        nonce?.let { pendingStore.read(it) }?.takeIf { it.busyUntilAt > 0L }?.busyUntilAt
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    override suspend fun handleWhistleAccept(messageJson: String): WhistleInboundResult = applyAccept(messageJson)

    override suspend fun handleWhistleBusy(messageJson: String): WhistleInboundResult = applyBusy(messageJson)

    override suspend fun handleWhistleRebind(messageJson: String): WhistleInboundResult = applyRebind(messageJson)

    override suspend fun handleWhistleClose(messageJson: String): WhistleInboundResult = applyClose(messageJson)

    override suspend fun closeWhistle(
        conversationId: String,
        reason: WhistleCloseReason,
    ): Result<Unit> = closeThread(conversationId, reason)

    override suspend fun eraseAtOrganisation(conversationId: String): Result<Unit> = eraseThreadAtOrganisation(conversationId)

    /**
     * The local `WHISTLE`/`PENDING` conversation for a whistle that has just been opened.
     *
     * The organisation participant starts on the *public opener DID* from the directory and is
     * rebound to the per-thread DID when the accept arrives. `Conversation.displayName` already
     * falls back to `name` for a whistle, so setting the organisation name here makes the existing
     * chat list render it with no UI change.
     */
    private suspend fun buildConversation(
        conversationId: String,
        organization: Organization,
        whistleDid: String,
        createdAt: Long,
    ): Conversation = Conversation(
        id = conversationId,
        name = organization.name,
        participants = listOf(
            Participant(
                userId = whistleDid,
                // Local only. It is written to this device's row so the chat renders the same way
                // a 1:1 does, and it is never placed in any whistle message.
                displayName = ourDisplayName(),
                avatarUrl = null,
                role = ParticipantRole.MEMBER,
                joinedAt = createdAt,
                isCurrentUser = true,
            ),
            Participant(
                userId = organization.did,
                displayName = organization.name,
                avatarUrl = null,
                role = ParticipantRole.MEMBER,
                joinedAt = createdAt,
                isCurrentUser = false,
            ),
        ),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = createdAt,
        updatedAt = createdAt,
        type = ConversationType.WHISTLE,
        status = ConversationStatus.PENDING,
        avatarUrl = organization.logoUrl,
        orgId = organization.id,
    )

    internal suspend fun findWhistleByParticipant(participantDid: String): Conversation? {
        val candidates = conversationDao.findWhistleConversationCandidates(participantDid)
        return ConversationMapper.firstWithParticipant(candidates, participantDid)
            ?.let { ConversationMapper.toDomainModel(it) }
    }

    /**
     * Inserts a message of the thread: [messageId] is its local id and [wireId] the id it travels
     * under, which for a frame from the organisation is the frame's id. The caller has checked that
     * [senderDid]'s message with that wire id is not stored.
     */
    internal suspend fun storeMessage(
        messageId: String,
        wireId: String,
        conversationId: String,
        senderDid: String,
        content: String,
        status: MessageStatus,
        timestamp: Long,
    ) {
        val message = Message(
            id = messageId,
            conversationId = conversationId,
            senderId = senderDid,
            content = content,
            timestamp = timestamp,
            status = status,
            type = MessageType.TEXT,
            wireId = wireId,
        )
        messageDao.insertNewMessage(MessageMapper.toEntity(message))
        conversationDao.updateTimestamp(conversationId, timestamp, System.currentTimeMillis())
    }

    /** Undoes a half-opened whistle so the user is not left with a thread that never sent. */
    private suspend fun rollBack(conversationId: String, nonce: String) {
        pendingStore.delete(nonce)
        conversationDao.deleteConversationById(conversationId)
    }

    // the open

    /**
     * The open stays unconfirmed: the source is told with the queued messages marked `FAILED`. The
     * record stays, so an accept that comes later still activates the whistle and flushes them.
     */
    private suspend fun giveUpOpen(nonce: String, pending: PendingWhistle) {
        pendingStore.change(nonce) { it.copy(openGivenUp = true) } ?: return
        val conversationId = pending.conversationId ?: return
        for (row in queuedRows(conversationId)) {
            messageDao.transitionStatus(row.id, listOf(MessageStatus.SENDING.name), MessageStatus.FAILED.name)
        }
        Logger.w(TAG, "A whistle open was not delivered - the source is told")
    }

    override suspend fun isOpenUnconfirmed(conversationId: String): Boolean = unconfirmedOpenOf(conversationId) != null

    override suspend fun resendOpen(conversationId: String): WhistleOpenResend {
        val (nonce, pending) = unconfirmedOpenOf(conversationId) ?: return WhistleOpenResend.NOT_AN_OPEN

        // The same gap as the automatic sends keep, so a run of taps is not a run of sends
        val now = System.currentTimeMillis()
        if (now - pending.openLastAttemptAt < AppConstants.Whistle.OPEN_MIN_GAP_MS) return WhistleOpenResend.NOT_SENT
        // A new round of attempts, by the source's request; the mediator's own cap on first
        // contacts still bounds it
        pendingStore.change(nonce) { it.copy(openGivenUp = false, openAttempts = 0) } ?: return WhistleOpenResend.NOT_AN_OPEN
        for (row in queuedRows(conversationId)) {
            messageDao.transitionStatus(row.id, listOf(MessageStatus.FAILED.name), MessageStatus.SENDING.name)
        }
        // Sent from the link, which comes up for it or is up already
        whistleWire.wakeAfter(pending.whistleDid, 0L)
        return WhistleOpenResend.SENT
    }

    /** The nonce and record of the open of the pending whistle [conversationId], when the mediator has not confirmed it. */
    private suspend fun unconfirmedOpenOf(conversationId: String): Pair<String, PendingWhistle>? {
        val nonce = pendingStore.nonceOfConversation(conversationId) ?: return null
        val pending = pendingStore.read(nonce) ?: return null
        if (pending.openConfirmed || pending.openId == null || !isPendingWhistleConversation(conversationId)) return null
        return nonce to pending
    }

    /** How a send of an open ended. */
    private enum class OpenSend { CONFIRMED, UNCONFIRMED, REFUSED, NOT_CONNECTED }

    /**
     * Packs and sends the open [pending] describes on its link, under the id it had. A NACK that
     * says the mediator has seen this id is a confirmation: the first send arrived and only its
     * answer was lost.
     */
    private suspend fun sendOpen(nonce: String, pending: PendingWhistle): OpenSend {
        val openId = pending.openId ?: return OpenSend.REFUSED
        val envelope = buildOpenEnvelope(
            messageId = openId,
            whistleDid = pending.whistleDid,
            openerDid = pending.openerDid,
            orgId = pending.orgId,
            nonce = nonce,
        )
        return try {
            when (val answer = whistleWire.send(pending.whistleDid, pending.openerDid, envelope, openNavia = true)) {
                is AckResult.Acked -> OpenSend.CONFIRMED
                is AckResult.Nacked -> when (answer.code) {
                    NackCode.REPLAYED -> OpenSend.CONFIRMED
                    NackCode.RATE_LIMITED, NackCode.UNAVAILABLE -> OpenSend.UNCONFIRMED
                    else -> OpenSend.REFUSED
                }
                is AckResult.TimedOut -> OpenSend.UNCONFIRMED
                else -> OpenSend.NOT_CONNECTED
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: NaviaClosedException) {
            OpenSend.NOT_CONNECTED
        } catch (e: Exception) {
            Logger.w(TAG, "A whistle open could not be sent: ${e.javaClass.simpleName}")
            OpenSend.REFUSED
        }
    }

    internal suspend fun isPendingWhistleConversation(conversationId: String?): Boolean {
        val conversation = conversationId?.let { conversationDao.getConversationById(it) } ?: return false
        return conversation.type == ConversationType.WHISTLE.name && conversation.status == ConversationStatus.PENDING.name
    }

    /** The messages of [conversationId] that wait for the accept, oldest first. */
    private suspend fun queuedRows(conversationId: String) = (messageDao.getStaleSendingMessages(Long.MAX_VALUE) + messageDao.getFailedMessages())
        .filter { it.conversationId == conversationId }
        .distinctBy { it.id }
        .sortedBy { it.timestamp }

    /** A DID of the server's side, which never names a whistle thread. */
    internal suspend fun isServerDid(did: String): Boolean = did == BuildConfig.FIXED_MEDIATOR_DID || did == mediatorDidRepository.getOwnMediatorDid()

    /**
     * Sends the whistle's queue to the thread DID. A failure leaves the rows SENDING or FAILED,
     * which the outbox replays; the accept itself has been applied and still stores its auto reply.
     */
    internal suspend fun flushQueue(conversationId: String, includeFailed: Boolean = true) {
        try {
            messageRepository.flushWhistleQueue(conversationId, includeFailed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Could not flush the whistle queue: ${e.javaClass.simpleName}")
        }
    }

    /**
     * The `whistle-open` envelope, exactly as `docs/protocols/whistles.md`, "Handshake messages" defines it.
     *
     * Written as its own function that receives no profile, no clock and no device information, so
     * there is no field in scope here that could leak one. Adding anything to this body is a
     * deliberate act, not an accident.
     */
    private fun buildOpenEnvelope(
        messageId: String,
        whistleDid: String,
        openerDid: String,
        orgId: String,
        nonce: String,
    ): String = JSONObject().apply {
        put(FIELD_ID, messageId)
        put(FIELD_TYPE, DidCommTypes.WHISTLE_OPEN)
        put(FIELD_FROM, whistleDid)
        put(FIELD_TO, JSONArray().put(openerDid))
        put(
            FIELD_BODY,
            JSONObject().apply {
                put(FIELD_ORG_ID, orgId)
                put(FIELD_NONCE, nonce)
                put(FIELD_PROTOCOL, PROTOCOL_VERSION)
            },
        )
    }.toString()

    /** base64url without padding, over 32 bytes from [SecureRandom] (`docs/protocols/whistles.md`, "Handshake messages"). */
    private fun generateNonce(): String {
        val bytes = ByteArray(NONCE_BYTES)
        SecureRandom().nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    /**
     * This device's display name, for the local participant row only.
     *
     * Empty when there is no profile: the whistle chat labels itself with the organisation name,
     * so nothing in the UI depends on this being filled in.
     */
    private suspend fun ourDisplayName(): String = try {
        userRepository.getCurrentUser()?.displayName.orEmpty().trim()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(TAG, "Could not read the profile display name")
        ""
    }

    /** Whether [did] is a `did:peer:2` within the length every whistle DID is held to. */
    internal fun isWellFormedPeerDid(did: String): Boolean = PeerDid.isWellFormed(did)

    internal companion object {
        const val TAG = "WhistleRepository"

        const val PROTOCOL_VERSION = "2.0"

        /** How often a close waiting for its link looks whether it is authenticated yet. */
        const val LINK_POLL_MS = 250L

        const val AUTO_REPLY_ID_PREFIX = "whistle-auto-reply-"

        /** The id of [conversationId]'s auto reply: one per whistle, printable ASCII within `docs/protocols/whistles.md`, "Transport: one socket over Tor per whistle". */
        fun autoReplyId(conversationId: String): String = AUTO_REPLY_ID_PREFIX + conversationId

        /** 32 random bytes, as the whistles protocol requires. */
        const val NONCE_BYTES = 32

        const val FIELD_ID = "id"
        const val FIELD_RK = "rk"
        const val FIELD_TYPE = "type"
        const val FIELD_FROM = "from"
        const val FIELD_TO = "to"
        const val FIELD_BODY = "body"
        const val FIELD_ORG_ID = "org_id"
        const val FIELD_NONCE = "nonce"
        const val FIELD_PROTOCOL = "protocol"
        const val FIELD_THREAD_DID = "thread_did"
        const val FIELD_AUTO_REPLY = "auto_reply"
        const val FIELD_REASON = "reason"
        const val FIELD_NOTE = "note"
        const val FIELD_RETRY_AFTER = "retry_after_s"
    }
}
