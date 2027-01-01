package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.data.attachments.control.BlobControlFailure
import com.nyx.nyxchat.data.attachments.control.BlobControlResult
import com.nyx.nyxchat.data.attachments.control.BlobDownloadGrant
import com.nyx.nyxchat.data.attachments.control.BlobFeatureJudge
import com.nyx.nyxchat.data.attachments.control.BlobGrants
import com.nyx.nyxchat.data.attachments.control.BlobUploadGrant
import com.nyx.nyxchat.data.attachments.control.WhistleBlobControl
import com.nyx.nyxchat.data.devices.NewMailboxWait
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.data.tor.OnionHosts
import com.nyx.nyxchat.data.tor.TorHttp
import com.nyx.nyxchat.data.whistle.ControlReply
import com.nyx.nyxchat.data.whistle.MailboxLinks
import com.nyx.nyxchat.data.whistle.WhistleControl
import com.nyx.nyxchat.domain.devices.DeviceReceiveDids
import com.nyx.nyxchat.domain.message.AppVisibility
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.MediatorFeature
import com.nyx.nyxchat.domain.whistle.MailboxDids
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import okhttp3.OkHttpClient
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/** The three calls the transfer layer makes for the blobs of one lane: the grants, and the bytes up and down. */
class BlobLane(
    val grants: BlobGrants,
    val uploads: BlobUploads,
    val downloads: BlobDownloads,
    /** Whether the lane is a mailbox's. */
    val mailbox: Boolean = false,
)

/** An account with a link of its own: [did] is ours in that chat, a mailbox DID when [mailbox], else a whistle DID. */
class BlobAccount(val did: String, val mailbox: Boolean)

/**
 * The blob lane of the whistle threads and of the chats on a mailbox (`docs/protocols/attachments.md`), kept apart from the main
 * account's: the grants are asked on the account's own link, and the bytes move through Tor to
 * the mediator's onion relay. Nothing of such a chat's blobs reaches the main socket,
 * [BlobGrants] or the clearnet [BlobHttpClient].
 */
interface WhistleBlobLanes {
    /**
     * The lane of the whistle thread or mailbox chat [conversationId], or null when it is neither, or
     * its account cannot be named. A mailbox chat never gets the main account's lane: when this is null the caller
     * is sure the chat is not on a mailbox.
     */
    suspend fun laneOf(conversationId: String): BlobLane?

    /**
     * The lane of the mailbox [did], for the blobs of a chat that is gone with its row: the account is named by the caller,
     * who read it while the row stood.
     */
    suspend fun laneOfMailbox(did: String): BlobLane? = null

    /** The account [conversationId]'s blobs are asked from, or null when it is neither a whistle thread nor a mailbox chat. */
    suspend fun accountOf(conversationId: String): BlobAccount? = null

    /** Forgets what the lanes kept of the accounts: the app lock and a logout call it ([TransferManager.stopForLock]). */
    fun clear() = Unit
}

/** The control plane of the mailbox links, taken on first use: the lane of a build with no mailbox chat never builds [MailboxLinks]. */
private class LazyMailboxControl(private val links: dagger.Lazy<MailboxLinks>) : WhistleControl {
    override suspend fun request(whistleDid: String, type: String, requires: Set<MediatorFeature>, members: JSONObject, timeoutMs: Long): ControlReply = links.get().request(whistleDid, type, requires, members, timeoutMs)

    override val authentications: SharedFlow<String> get() = links.get().authentications
}

/** No whistle lane: the transfer layer of a build or a test that has no whistles. */
internal object NoWhistleBlobLanes : WhistleBlobLanes {
    override suspend fun laneOf(conversationId: String): BlobLane? = null
}

/**
 * [WhistleBlobLanes] over the account's own link ([WhistleControl] for a whistle, the mailbox links for a mailbox chat) and Tor ([TorHttp]).
 *
 * A whistle's account is its DID, our own participant of the thread, and the `target` of every grant is the organisation's.
 * A mailbox chat's account is its own mailbox DID; its grants go on that mailbox's link with no target, and its bytes
 * on the isolation key `<DID>/blob`. On a linked device that DID is the one it speaks as under the DID the chat names.
 * A mailbox that writes nothing yet is answered as a link that is down, with nothing asked, and a linked device asks no
 * delete from a mailbox: the blob may be one the account was granted or another device uploaded, so the delete is answered
 * done and the object expires. A chat a linked device at Maximum has no DID in yet has a lane that asks nothing
 * ([MailboxChats.awaitsMailbox]): it waits as a link that is down. What an account keeps beside its lane, across items and
 * passes, is its two places for transfers, its onion host and its judgement of `blob/1`.
 *
 * A thread that is closed, or gone, has a lane whose grants and transfers refuse every call.
 */
@Singleton
class TorWhistleBlobLanes internal constructor(
    private val conversations: ConversationDao,
    private val control: WhistleControl,
    private val mailboxControl: WhistleControl,
    private val mailboxDids: MailboxDids,
    private val onionHosts: OnionHosts,
    private val foreground: () -> Boolean,
    private val newClient: suspend (String) -> OkHttpClient,
    private val holdMailbox: (String, Long) -> Unit = { _, _ -> },
    private val ownDids: DeviceReceiveDids = DeviceReceiveDids.None,
    private val writesNothingYet: suspend (String) -> Boolean = { false },
    private val linkedDevice: suspend () -> Boolean = { false },
    private val awaitsMailbox: suspend (String) -> Boolean = { false },
) : WhistleBlobLanes {

    @Inject
    constructor(
        conversations: ConversationDao,
        control: WhistleControl,
        mailboxLinks: dagger.Lazy<MailboxLinks>,
        mailboxDids: MailboxDids,
        torHttp: TorHttp,
        onionHosts: OnionHosts,
        visibility: AppVisibility,
        ownDids: DeviceReceiveDids,
        mailboxWait: NewMailboxWait,
        linked: LinkedAccount,
        mailboxChats: MailboxChats,
    ) : this(
        conversations,
        control,
        LazyMailboxControl(mailboxLinks),
        mailboxDids,
        onionHosts,
        visibility::isVisible,
        { key -> torHttp.builder(key).callTimeout(0, TimeUnit.MILLISECONDS).build() },
        { did, millis -> mailboxLinks.get().holdFor(did, millis) },
        ownDids,
        mailboxWait::holdsSealing,
        linked::isLinkedDevice,
        mailboxChats::awaitsMailbox,
    )

    /** [mailboxControl] for a mailbox that writes: one that does not yet is answered as one whose link is down. */
    private val askedOfMailbox: WhistleControl = object : WhistleControl {
        override suspend fun request(whistleDid: String, type: String, requires: Set<MediatorFeature>, members: JSONObject, timeoutMs: Long): ControlReply {
            if (writesNothingYet(whistleDid)) {
                return ControlReply(ControlResult.NotSent(ControlResult.NotSent.Reason.NOT_CONNECTED), 0)
            }
            return mailboxControl.request(whistleDid, type, requires, members, timeoutMs)
        }

        override val authentications: SharedFlow<String> get() = mailboxControl.authentications
    }

    private class Account {
        val places = Semaphore(TorBlobTransfers.PLACES)
        val hostIndex = AtomicInteger(0)
        val judge = BlobFeatureJudge()
    }

    private val accounts = ConcurrentHashMap<String, Account>()

    override suspend fun laneOf(conversationId: String): BlobLane? {
        if (awaitsMailbox(conversationId)) return BlobLane(grants = WaitingForMailbox, uploads = WaitingForMailbox, downloads = WaitingForMailbox, mailbox = true)
        val account = laneAccountOf(conversationId)?.takeIf { it.did.isNotBlank() } ?: return null
        return laneFor(account, isOpen = { laneAccountOf(conversationId)?.isOpen == true }, organisation = { laneAccountOf(conversationId)?.organisation })
    }

    override suspend fun accountOf(conversationId: String): BlobAccount? = laneAccountOf(conversationId)?.takeIf { it.did.isNotBlank() }?.let { BlobAccount(it.did, it.mailbox) }

    override suspend fun laneOfMailbox(did: String): BlobLane = laneFor(LaneAccount(did, organisation = null, isOpen = true, mailbox = true), isOpen = { true }, organisation = { null })

    private fun laneFor(account: LaneAccount, isOpen: suspend () -> Boolean, organisation: suspend () -> String?): BlobLane {
        val kept = accounts.computeIfAbsent(account.did) { Account() }
        val transfers = TorBlobTransfers(
            newClient = { newClient(account.isolationKey) },
            urls = OnionBlobUrls(onionHosts, kept.hostIndex),
            places = kept.places,
            foreground = foreground,
            hostIndex = kept.hostIndex,
            isOpen = isOpen,
        )
        val grants = if (account.mailbox) {
            NoDeleteOnLinked(WhistleBlobControl(account.did, isOpen, { null }, askedOfMailbox, kept.judge, needsTarget = false))
        } else {
            WhistleBlobControl(account.did, isOpen, organisation, control, kept.judge)
        }
        // A mailbox's link retires when it is idle, and its `/blob` port goes with it: a transfer holds the link for as long as it runs
        if (account.mailbox) {
            val held = HeldTransfers(account.did, holdMailbox, transfers, transfers)
            return BlobLane(grants = grants, uploads = held, downloads = held, mailbox = true)
        }
        return BlobLane(grants = grants, uploads = transfers, downloads = transfers)
    }

    /** A mailbox's grants, but for the delete a linked device does not ask: its row is done with. */
    private inner class NoDeleteOnLinked(private val asked: BlobGrants) : BlobGrants by asked {
        override suspend fun delete(blobId: String): BlobControlResult<Unit> = if (linkedDevice()) BlobControlResult.Success(Unit) else asked.delete(blobId)
    }

    /** The accounts' places, onion hosts and judgements of `blob/1` go with the session, as the app lock or a logout ends it. */
    override fun clear() {
        accounts.clear()
    }

    /**
     * A whistle thread or a mailbox chat as the lane reads it: [did] is ours, [organisation] the other participant of a whistle
     * thread (none for a mailbox chat), [isOpen] false once the whistle is closed, [mailbox] whether [did] is a mailbox DID.
     */
    private class LaneAccount(val did: String, val organisation: String?, val isOpen: Boolean, val mailbox: Boolean) {
        /** The Tor isolation key of the account's bytes: a whistle's is its link's, a mailbox's is its own `/blob` one. */
        val isolationKey: String get() = if (mailbox) "$did/blob" else did
    }

    /** [conversationId] as a [LaneAccount]; null for any other conversation or a missing participant. */
    private suspend fun laneAccountOf(conversationId: String): LaneAccount? {
        val entity = conversations.getConversationById(conversationId) ?: return null
        val isOpen = entity.status != ConversationStatus.CLOSED.name
        if (entity.type != ConversationType.WHISTLE.name) {
            if (entity.type != ConversationType.DIRECT.name && entity.type != ConversationType.GROUP.name) return null
            val mailboxDid = ownMailboxOf(entity.participants, ownDids, mailboxDids) ?: return null
            return LaneAccount(mailboxDid, organisation = null, isOpen = isOpen, mailbox = true)
        }
        val participants = ConversationMapper.toDomainModel(entity).participants
        val own = participants.firstOrNull { it.isCurrentUser }?.userId?.takeIf { it.isNotBlank() } ?: return null
        val organisation = participants.firstOrNull { !it.isCurrentUser }?.userId?.takeIf { it.isNotBlank() && it != own }
        return LaneAccount(own, organisation, isOpen, mailbox = false)
    }
}

/**
 * The lane of a chat that waits for its mailbox: nothing is asked and nothing sent, what waits stays as one whose link is down
 * leaves it, and a delete is done with, as the chat only has such a lane on a linked device.
 */
private object WaitingForMailbox : BlobGrants, BlobUploads, BlobDownloads {
    private val down = BlobControlResult.Failed(BlobControlFailure.NotSent(ControlResult.NotSent.Reason.NOT_CONNECTED))

    override suspend fun requestUpload(ciphertextSize: Long, transports: List<BlobTransport>): BlobControlResult<BlobUploadGrant> = down

    override suspend fun requestDownload(blobId: String, ciphertextSize: Long, transports: List<BlobTransport>): BlobControlResult<BlobDownloadGrant> = down

    override suspend fun delete(blobId: String): BlobControlResult<Unit> = BlobControlResult.Success(Unit)

    override suspend fun put(target: BlobTarget, ciphertextSize: Long, file: java.io.File, offset: Long, length: Long): BlobPutResult = BlobPutResult.Failed(BlobHttpFailure.Network)

    override suspend fun queryUpload(target: BlobTarget, ciphertextSize: Long): BlobPutResult = BlobPutResult.Failed(BlobHttpFailure.Network)

    override suspend fun get(target: BlobTarget, blobId: String, ciphertextSize: Long, offset: Long, sink: java.io.OutputStream): BlobGetResult = BlobGetResult.Failed(BlobHttpFailure.Network)
}

/** The bytes of a mailbox chat, with the mailbox's link held for as long as one call runs, so the link's idle release cannot cut the transfer. */
private class HeldTransfers(
    private val did: String,
    private val hold: (String, Long) -> Unit,
    private val uploads: BlobUploads,
    private val downloads: BlobDownloads,
) : BlobUploads,
    BlobDownloads {

    override suspend fun put(target: BlobTarget, ciphertextSize: Long, file: java.io.File, offset: Long, length: Long): BlobPutResult = held { uploads.put(target, ciphertextSize, file, offset, length) }

    override suspend fun queryUpload(target: BlobTarget, ciphertextSize: Long): BlobPutResult = held { uploads.queryUpload(target, ciphertextSize) }

    override suspend fun get(target: BlobTarget, blobId: String, ciphertextSize: Long, offset: Long, sink: java.io.OutputStream): BlobGetResult = held { downloads.get(target, blobId, ciphertextSize, offset, sink) }

    private suspend fun <T> held(block: suspend () -> T): T = kotlinx.coroutines.coroutineScope {
        hold(did, HOLD_MS)
        val ticker = launch {
            while (true) {
                delay(HOLD_MS / 2)
                hold(did, HOLD_MS)
            }
        }
        try {
            block()
        } finally {
            ticker.cancel()
        }
    }

    private companion object {
        const val HOLD_MS = 90_000L
    }
}
