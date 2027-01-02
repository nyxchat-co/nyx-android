package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.data.directory.MediatorOriginConfig
import com.nyx.nyxchat.data.local.database.dao.PendingInvitationDao
import com.nyx.nyxchat.data.local.database.endOnLock
import com.nyx.nyxchat.data.local.database.entity.PendingInvitationEntity
import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.data.navia.NaviaClosedException
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.prekey.InviteKeyDirectory
import com.nyx.nyxchat.data.prekey.InviteSlotDirectory
import com.nyx.nyxchat.data.prekey.KeyResult
import com.nyx.nyxchat.data.prekey.SlotResult
import com.nyx.nyxchat.di.WebSocketScope
import com.nyx.nyxchat.domain.control.ContactFingerprint
import com.nyx.nyxchat.domain.control.KnownTags
import com.nyx.nyxchat.domain.control.KnownTagsBlob
import com.nyx.nyxchat.domain.invite.InviteCodeLimitException
import com.nyx.nyxchat.domain.invite.InviteCodePayload
import com.nyx.nyxchat.domain.invite.InviteKeyUnavailableException
import com.nyx.nyxchat.domain.invite.InviteSlotCodec
import com.nyx.nyxchat.domain.invite.SealedCode
import com.nyx.nyxchat.domain.invite.SlotKeys
import com.nyx.nyxchat.domain.invite.WordCode
import com.nyx.nyxchat.domain.invite.model.AcceptInvitationRequest
import com.nyx.nyxchat.domain.invite.model.AcceptInvitationResult
import com.nyx.nyxchat.domain.invite.model.CodeTake
import com.nyx.nyxchat.domain.invite.model.ConnectionInvitation
import com.nyx.nyxchat.domain.invite.model.InvitationRejectionReason
import com.nyx.nyxchat.domain.invite.model.InviteCode
import com.nyx.nyxchat.domain.invite.model.PendingConnection
import com.nyx.nyxchat.domain.invite.repository.InviteRepository
import com.nyx.nyxchat.domain.invite.repository.ShownCode
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.InviteKeys
import com.nyx.nyxchat.domain.model.PeerBundle
import com.nyx.nyxchat.domain.model.RoutedFrame
import com.nyx.nyxchat.domain.pay.MarkKind
import com.nyx.nyxchat.domain.pay.OpenInvite
import com.nyx.nyxchat.domain.pay.PayFunding
import com.nyx.nyxchat.domain.pay.PaymentRequiredException
import com.nyx.nyxchat.domain.repository.ContactRepository
import com.nyx.nyxchat.domain.repository.ContactVerificationRepository
import com.nyx.nyxchat.domain.repository.MediatorDidRepository
import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.domain.repository.NaviaRepository
import com.nyx.nyxchat.domain.repository.UserRepository
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.repository.canSendFrom
import com.nyx.nyxchat.domain.websocket.MainSocketSettler
import com.nyx.nyxchat.domain.websocket.model.AckResult
import com.nyx.nyxchat.domain.websocket.model.AdvertiseRequest
import com.nyx.nyxchat.domain.websocket.model.DidClass
import com.nyx.nyxchat.domain.websocket.model.MediatorNackedException
import com.nyx.nyxchat.domain.websocket.model.NackCode
import com.nyx.nyxchat.domain.websocket.model.SendUnconfirmedException
import com.nyx.nyxchat.domain.whistle.MailboxHold
import com.nyx.nyxchat.domain.whistle.ReceiveDidFactory
import com.nyx.nyxchat.utils.Base64Url
import com.nyx.nyxchat.utils.logging.Logger
import com.nyx.nyxchat.utils.logging.redact
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import uniffi.navia_core.DidCommException
import java.security.SecureRandom
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Implementation of InviteRepository
 * Handles invitation logic and communication with backend services
 *
 * Our invite DIDs and the scanner's PENDING DIRECT DID are advertised as class `connection`
 * (`docs/protocols/push.md`, "Advertise attributes and hints"), and an offer the sweep removes, or one deleted,
 * has its DID advertised again as it now stands.
 */
@Singleton
class InviteRepositoryImpl @Inject constructor(
    internal val webSocketRepository: WebSocketRepository,
    private val naviaRepository: NaviaRepository,
    private val naviaManager: NaviaManager,
    private val mediatorAuthAdvertiser: MediatorAuthAdvertiser,
    private val mediatorDidRepository: MediatorDidRepository,
    internal val messageRepository: MessageRepository,
    private val userRepository: UserRepository,
    internal val contactRepository: ContactRepository,
    private val mediatorOrigin: MediatorOriginConfig,
    internal val pendingInvitationDao: PendingInvitationDao,
    internal val contactVerification: ContactVerificationRepository,
    private val keyDirectory: InviteKeyDirectory,
    internal val receiveDids: ReceiveDidFactory,
    private val slotDirectory: InviteSlotDirectory,
    private val slotCodec: InviteSlotCodec,
    private val wordCode: WordCode,
    internal val pay: PayFunding,
    @WebSocketScope private val scope: CoroutineScope,
    internal val newContactRings: com.nyx.nyxchat.domain.devices.NewContactRings = com.nyx.nyxchat.domain.devices.NewContactRings.None,
    private val mainSocket: dagger.Lazy<MainSocketSettler>,
    private val mailboxes: MailboxHold = MailboxHold.None,
) : InviteRepository {

    companion object {
        internal const val TAG = "InviteRepository"
        internal const val INVITE_FLOW_TAG = "INVITE_FLOW_SENDER"
        internal const val PENDING_CONNECTIONS_CATEGORY = "pending_connections"
        private const val CODE_SALT_BYTES = 16

        // Field names of the stored pending-connection record
        internal const val FIELD_MY_PAIRWISE_DID = "my_pairwise_did"
        internal const val FIELD_MY_SERVER_DID = "my_server_did"
        internal const val FIELD_NONCE = "nonce"
        internal const val FIELD_CONTACT_NAME = "contact_name"
        internal const val FIELD_TIMESTAMP = "timestamp"
        internal const val FIELD_ENTRIES = "entries"
        internal const val FIELD_ACCEPTED_SENDER_DID = "accepted_sender_did"
        internal const val FIELD_ACCEPTED_SENDER_NAME = "accepted_sender_name"
        internal const val FIELD_ACCEPTED_AT = "accepted_at"
        internal const val FIELD_EXPORTED = "exported"
        internal const val FIELD_KIND = "kind"
        internal const val FIELD_EXPIRES_AT = "expires_at"
        internal const val FIELD_SLOT_ID = "slot_id"
        internal const val FIELD_REQUESTED_BY = "requested_by"
        internal const val FIELD_REQUEST_NOTE = "request_note"
        internal const val FIELD_DECLINED = "declined"
        internal const val FIELD_PAIR_SECRET = "pair"
        internal const val FIELD_MERGE_INTO = "merge_into"

        /**
         * Key of the index record inside [PENDING_CONNECTIONS_CATEGORY]. Cannot collide with a
         * nonce, which is always 32 hex characters.
         */
        internal const val PENDING_INDEX_KEY = "__pending_index"

        /** The nonce of the code made last, so a refresh revokes it after the screen or the process is gone. Cannot collide with a nonce. */
        internal const val LAST_CODE_KEY = "__last_code"

        /** The slots a revoke could not drop, to drop again on the next connect. Cannot collide with a nonce. */
        internal const val SLOT_DROPS_KEY = "__slot_drops"
    }

    /** Serializes [acceptInvitation]; this class is a singleton, so one lock covers the app. */
    private val acceptMutex = Mutex()

    /**
     * Held around every read-modify-write of the pending index ([PENDING_INDEX_KEY]): the index is
     * one record, rewritten whole. Without it, an accept burning one nonce on the reconnect path
     * and [generateInviteLink] adding another could each write back the list they read, and the
     * later write would drop the other's change: a new offer lost from the index is never
     * re-advertised nor swept, and an accept recorded on it is never resumed. Taken after
     * [acceptMutex] where both are held.
     */
    private val indexMutex = Mutex()

    /** Held around every read-modify-write of [SLOT_DROPS_KEY] and [LAST_CODE_KEY]. */
    private val ledgerMutex = Mutex()

    private val unconfirmedAcceptSignals = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    override val unconfirmedAccepts: Flow<Unit> = unconfirmedAcceptSignals.asSharedFlow()

    /** Through [NaviaRepository], whose operations open Navia on demand. */
    internal val onDemandNavia = object : AcceptNavia {
        override val opensNavia = true

        override suspend fun read(key: String) = naviaRepository.getSecureData(PENDING_CONNECTIONS_CATEGORY, key)

        override suspend fun insert(key: String, value: String) = naviaRepository.storeSecureData(PENDING_CONNECTIONS_CATEGORY, key, value)

        override suspend fun update(key: String, value: String) = naviaRepository.updateSecureData(PENDING_CONNECTIONS_CATEGORY, key, value)

        override suspend fun remove(key: String) = naviaRepository.removeSecureData(PENDING_CONNECTIONS_CATEGORY, key)

        override suspend fun pack(message: String, from: String, to: String) = naviaRepository.packRouted(message, from, to)
    }

    /**
     * Through [NaviaManager]'s `IfOpen` operations, which never open Navia. A closed Navia is
     * thrown on as [NaviaClosedException] rather than answered as an error, so the pass that
     * meets it stops where it is instead of reading it as a missing record or a failed accept.
     */
    internal val openNaviaOnly = object : AcceptNavia {
        override val opensNavia = false

        override suspend fun read(key: String) = onOpenNavia<String?>("Failed to retrieve data") {
            try {
                naviaManager.getIfOpen(PENDING_CONNECTIONS_CATEGORY, key)
            } catch (e: DidCommException) {
                // A missing record reads as null, as NaviaRepositoryImpl.getSecureData has it
                if (e.message?.contains("not found", ignoreCase = true) == true) null else throw e
            }
        }

        override suspend fun insert(key: String, value: String) = onOpenNavia("Failed to store data") {
            naviaManager.insertIfOpen(PENDING_CONNECTIONS_CATEGORY, key, value)
        }

        override suspend fun update(key: String, value: String) = onOpenNavia("Failed to update data") {
            naviaManager.updateIfOpen(PENDING_CONNECTIONS_CATEGORY, key, value)
        }

        override suspend fun remove(key: String) = onOpenNavia("Failed to remove data") {
            naviaManager.removeIfOpen(PENDING_CONNECTIONS_CATEGORY, key)
        }

        override suspend fun pack(message: String, from: String, to: String) = onOpenNavia("Failed to pack message") {
            naviaManager.packRoutedIfOpen(message, from, to)
        }
    }

    /**
     * [call]'s value as a success and any failure as an error, as [NaviaRepository] answers, except
     * a closed Navia ([NaviaClosedException]) and a cancellation, which reach the caller as thrown.
     */
    private inline fun <T> onOpenNavia(
        failure: String,
        call: () -> T,
    ): com.nyx.nyxchat.domain.model.Result<T> = try {
        com.nyx.nyxchat.domain.model.Result.Success(call())
    } catch (e: CancellationException) {
        throw e
    } catch (e: NaviaClosedException) {
        throw e
    } catch (e: Exception) {
        // By type only: Navia's text can quote DIDs, and callers log this error
        com.nyx.nyxchat.domain.model.Result.Error(AppError.GeneralError("$failure: ${e.javaClass.simpleName}"))
    }

    /** A fresh invite DID: advertised, with the one-time keys of its first session. */
    private class PreparedInvite(val did: String, val serverDid: String, val bundle: PeerBundle)

    /**
     * The DID an invite (a QR code or a word code) is made on, its advertise and its keys. Nothing is stored or
     * published yet; a failure after the DID exists withdraws it.
     */
    private suspend fun prepareInvite(): Result<PreparedInvite> {
        val myServerDid = mediatorDidRepository.getOrCreateOwnMediatorDid()
            ?: return Result.failure(Exception("Failed to get server DID"))

        // A mailbox has its own socket: the main one may be closed
        if (!receiveDids.usesMailboxes() && !webSocketRepository.isConnected.value) {
            Logger.e(TAG, "❌ WebSocket NOT CONNECTED! Cannot generate invite")
            return Result.failure(Exception("WebSocket not connected. Please check your connection."))
        }
        Logger.d(TAG, "✅ WebSocket connected, proceeding with invite generation")

        // Expired pending connections are dead weight that still hold a pairwise DID.
        // Swept only once connected: a sweep removes the record, so a closing advertise it
        // could not send would be lost with it (docs/protocols/push.md, "Advertise attributes and hints").
        sweepExpiredInvites()

        // The server DID is the socket DID. The connection AUTH on every dial identifies
        // it, and the mediator writes its ACKs straight onto this socket rather than routing
        // them through DIDS_MAP, so it is never advertised; only the DIDs peers send to (like
        // the pairwise DID below) go into the mediator's DIDS_MAP.
        // The routing key is MEDIATOR_DID only, the mediator's fixed server DID.
        // The service endpoint is the mediator's own origin (https://host), the one it minted
        // its DID with, taken from the build's mediator URL.
        val serviceEndpoint = mediatorOrigin.origin
            ?: return Result.failure(IllegalStateException("Mediator origin is not configured"))
        val myPairwiseDid = when (
            val didResult = naviaRepository.generateDID(
                serviceEndpoint = serviceEndpoint,
                routingKeys = listOf(BuildConfig.FIXED_MEDIATOR_DID),
            )
        ) {
            is com.nyx.nyxchat.domain.model.Result.Success -> didResult.data
            is com.nyx.nyxchat.domain.model.Result.Error -> {
                Logger.e(TAG, "Failed to generate DID: ${didResult.exception.javaClass.simpleName}")
                return Result.failure(Exception("Failed to generate DID for peer"))
            }
            is com.nyx.nyxchat.domain.model.Result.Loading -> return Result.failure(Exception("Unexpected loading state during DID generation"))
        }
        Logger.d(TAG, "Generated pairwise DID: ${redact(myPairwiseDid)}")

        // Advertise the pairwise DID (AUTH #2) so the mediator routes to it.
        // An invite still pending is class `connection` (docs/protocols/push.md, "Advertise attributes and hints").
        when (val authResult = mediatorAuthAdvertiser.advertise(myPairwiseDid, AdvertiseRequest.Opening(DidClass.CONNECTION))) {
            is com.nyx.nyxchat.domain.model.Result.Success -> Logger.d(TAG, "AUTH #2 (pairwise) sent successfully, ACK received")
            is com.nyx.nyxchat.domain.model.Result.Error -> {
                Logger.e(TAG, "Failed to send AUTH message: ${authResult.exception.javaClass.simpleName}")
                return Result.failure(Exception("Failed to authenticate to server"))
            }
            is com.nyx.nyxchat.domain.model.Result.Loading -> return Result.failure(Exception("Timeout waiting for server ACK"))
        }

        // The one-time keys and the ML-KEM key. A refusal leaves an advertised DID the pending sweep never
        // sees, so it is closed here.
        val bundle = when (val minted = naviaRepository.mintRatchetBundle(myPairwiseDid)) {
            is com.nyx.nyxchat.domain.model.Result.Success -> minted.data
            else -> {
                withdraw(myPairwiseDid)
                return Result.failure(Exception("Failed to mint a ratchet bundle"))
            }
        }
        return Result.success(PreparedInvite(myPairwiseDid, myServerDid, bundle))
    }

    override suspend fun generateInviteLink(contactName: String): Result<String> {
        return try {
            Logger.d(TAG, "Generating invite link")

            // Without prekey/1 no code can carry a kem fingerprint: refuse before any DID is made
            if (!receiveDids.usesMailboxes() && !keyDirectory.listed()) return Result.failure(InviteKeyUnavailableException(permanent = true))

            val prepared = prepareInvite().getOrElse { return Result.failure(it) }
            val myPairwiseDid = prepared.did
            val bundle = prepared.bundle
            val nonce = generateSecureNonce()

            // The ML-KEM key is too long for a code: the mediator keeps it for the scanner and the code carries
            // its fingerprint. It comes before the pending record, so no code is shown for a key the mediator
            // did not store.
            (keyDirectory.publish(myPairwiseDid, bundle.kem) as? KeyResult.Failed)?.let {
                withdraw(myPairwiseDid)
                return Result.failure(InviteKeyUnavailableException(it.permanent))
            }

            // Store pending connection in Navia. This record is what an
            // incoming INVITE is validated against, so it must be written before
            // the QR code is handed to the user.
            // A QR code that was shown and never exported can be read by nobody now: its recognition slot goes
            // before the new one is put, so the screens opened over a day never fill the mediator's cap of open slots
            shownCodes().forEach { dropKnownTags(it.did, it.nonce) }
            publishKnownTags(myPairwiseDid, nonce)

            val pendingData = JSONObject().apply {
                put(FIELD_MY_PAIRWISE_DID, myPairwiseDid)
                put(FIELD_MY_SERVER_DID, prepared.serverDid)
                put(FIELD_NONCE, nonce)
                put(FIELD_CONTACT_NAME, contactName)
                put(FIELD_TIMESTAMP, System.currentTimeMillis())
                put(FIELD_PAIR_SECRET, newPairSecret())
            }

            when (
                val storeResult = naviaRepository.storeSecureData(
                    category = PENDING_CONNECTIONS_CATEGORY,
                    key = nonce,
                    value = pendingData.toString(),
                )
            ) {
                is com.nyx.nyxchat.domain.model.Result.Success -> {
                    indexPendingConnection(nonce, System.currentTimeMillis())
                    markInvites()

                    // Generate QR code data (contains pairwise DID, NOT server DID!)
                    // Cap the name to the same bound validateConnectionCode
                    // enforces, so this device can never mint a QR code its own
                    // scanner would reject.
                    val qrData = JSONObject().apply {
                        put("did", myPairwiseDid)
                        put("nonce", nonce)
                        put("name", contactName.take(AppConstants.Invite.MAX_QR_NAME_LENGTH).dropLastWhile(Char::isHighSurrogate))
                        // The identity key, one-time key, capability byte and kem fingerprint the scanner starts the Olm session from
                        put("rk", bundle.inviteKeys().encoded())
                    }

                    Logger.d(TAG, "Generated QR code data for ${redact(myPairwiseDid)}")

                    Result.success(qrData.toString())
                }
                is com.nyx.nyxchat.domain.model.Result.Error -> {
                    Logger.e(TAG, "Failed to store pending connection: ${storeResult.exception.javaClass.simpleName}")
                    Result.failure(Exception("Failed to store pending connection"))
                }
                is com.nyx.nyxchat.domain.model.Result.Loading -> Result.failure(Exception("Unexpected loading state"))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Failed to generate invite link: ${e.javaClass.simpleName}")
            Result.failure(e)
        }
    }

    private fun newPairSecret(): String = Base64Url.encode(ByteArray(ContactFingerprint.PAIR_SECRET_BYTES).also(SecureRandom()::nextBytes))

    /**
     * Puts the open slot beside the code's key: the sealed set of the recognition tags of this device's
     * kept chats, which a scanner reads to learn whether the code is a contact's. Best effort: with no
     * set, the code is answered as a stranger's would be.
     */
    private suspend fun publishKnownTags(did: String, nonce: String) {
        try {
            val locator = KnownTagsBlob.locate(did, nonce)
            val blob = KnownTagsBlob.seal(KnownTags.build(contactVerification.knownTags(did, nonce)), locator)
            if (slotDirectory.put(did, locator.id, blob, open = true, ttlMs = AppConstants.Invite.PENDING_CONNECTION_TTL_MS) !is SlotResult.Ok) {
                Logger.w(TAG, "The recognition set was not stored")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "The recognition set could not be made: ${e.javaClass.simpleName}")
        }
    }

    /** Drops the open recognition slot of the QR code [nonce]; one that could not be reached is queued, and lapses with the code otherwise. */
    private suspend fun dropKnownTags(did: String, nonce: String) {
        try {
            dropSlotOrQueue(did, KnownTagsBlob.locate(did, nonce).id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "The recognition set could not be dropped: ${e.javaClass.simpleName}")
        }
    }

    override suspend fun createInviteCode(): Result<InviteCode> {
        return try {
            Logger.d(TAG, "Creating a one-time code")
            // The slot's mediator is the one of the invite's own link; with mailboxes only the put knows whether it is listed
            if (!receiveDids.usesMailboxes() && !slotDirectory.listed()) return Result.failure(InviteKeyUnavailableException(permanent = true))

            makeRoomForCode()
            val prepared = prepareInvite().getOrElse { return Result.failure(it) }
            val did = prepared.did
            val nonce = generateSecureNonce()
            val sealed = try {
                val salt = ByteArray(CODE_SALT_BYTES).also(SecureRandom()::nextBytes)
                val encoded = InviteCodePayload.encode(did, nonce, prepared.bundle, salt)
                try {
                    slotCodec.seal(encoded)
                } finally {
                    encoded.fill(0)
                }
            } catch (e: Throwable) {
                withContext(NonCancellable) { withdraw(did) }
                throw e
            }
            if (sealed == null) {
                withdraw(did)
                return Result.failure(IllegalStateException("The invite is too long for a code"))
            }
            try {
                // A cancel between the put and the record would leave an advertised DID and a slot nobody knows
                withContext(NonCancellable) { publishCode(prepared, nonce, sealed) }
            } finally {
                sealed.code.fill(0)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(TAG, "Failed to create a one-time code: ${e.javaClass.simpleName}")
            Result.failure(e)
        }
    }

    /** Puts the slot, stores the record and remembers the code as the last shown; whatever fails leaves no slot, no record and no open DID. */
    private suspend fun publishCode(prepared: PreparedInvite, nonce: String, sealed: SealedCode): Result<InviteCode> {
        val did = prepared.did
        var slotPut = false
        var recorded = false
        try {
            // The slot, not the prekey directory, carries the ML-KEM key: it lives as long as the code does
            val put = slotDirectory.put(did, sealed.id, sealed.blob, open = false, ttlMs = AppConstants.Invite.CODE_TTL_MS)
            if (put !is SlotResult.Ok) {
                withdraw(did)
                return Result.failure(if (put is SlotResult.RateLimited) InviteCodeLimitException() else IllegalStateException("The slot was not stored"))
            }
            slotPut = true
            val now = System.currentTimeMillis()
            val record = PendingConnection(
                myPairwiseDid = did,
                myServerDid = prepared.serverDid,
                nonce = nonce,
                contactName = "",
                createdAt = now,
                kind = PendingConnection.Kind.CODE,
                expiresAt = now + AppConstants.Invite.CODE_TTL_MS,
                slotId = sealed.id,
                pairSecret = newPairSecret(),
            )
            val stored = naviaRepository.storeSecureData(PENDING_CONNECTIONS_CATEGORY, nonce, serializePendingConnection(record))
            if (stored !is com.nyx.nyxchat.domain.model.Result.Success) {
                dropSlotOrQueue(did, sealed.id)
                withdraw(did)
                return Result.failure(Exception("Failed to store pending connection"))
            }
            recorded = true
            indexPendingConnection(nonce, now)
            markInvites()
            if (!putLedgerKey(LAST_CODE_KEY, nonce)) Logger.w(TAG, "The code made could not be remembered for a refresh")
            return Result.success(InviteCode(nonce, wordCode.words(sealed.code)))
        } catch (e: Exception) {
            if (recorded) naviaRepository.removeSecureData(PENDING_CONNECTIONS_CATEGORY, nonce)
            if (slotPut) dropSlotOrQueue(did, sealed.id)
            withdraw(did)
            throw e
        }
    }

    /**
     * At the mediator's cap of live slots, the oldest code nobody has requested goes first, so a new visit never fails on a
     * cap it filled itself. The cap counts what the mediator counts: every code still inside its 24 hours, requested or
     * declined too, and each slot whose drop is still owed. With none left to revoke it throws [InviteCodeLimitException];
     * a revoke that did not go through lets the put try, which the mediator answers.
     */
    private suspend fun makeRoomForCode() {
        val now = System.currentTimeMillis()
        val live = possiblyLiveIndexEntries(now, onDemandNavia).mapNotNull { (entryNonce, _) ->
            readPendingConnection(entryNonce, onDemandNavia).getOrNull()?.takeIf { it.isCode && !it.isExpired(now) }?.let { entryNonce to it }
        }
        val recorded = live.mapNotNull { (_, pending) -> pending.slotId }.toSet()
        val owed = readSlotDrops(onDemandNavia).orEmpty().count { now - it.at <= AppConstants.Invite.CODE_TTL_MS && it.id !in recorded }
        var held = live.size + owed
        val revocable = live
            .filter { (_, pending) -> pending.requestedBy == null && !pending.declined }
            .sortedBy { (_, pending) -> pending.createdAt }
            .toMutableList()
        while (held >= AppConstants.Invite.MAX_LIVE_CODES) {
            val oldest = revocable.removeFirstOrNull() ?: throw InviteCodeLimitException()
            if (!revokeInviteCode(oldest.first)) return
            held--
        }
    }

    override suspend fun revokeInviteCode(nonce: String): Boolean {
        val pending = readPendingConnection(nonce, onDemandNavia).getOrNull()?.takeIf { it.isCode } ?: return true
        val dropped = pending.slotId?.let { dropSlotOrQueue(pending.myPairwiseDid, it) } ?: true
        deletePendingConnection(nonce).onFailure { return false }
        return dropped
    }

    override suspend fun revokeLastShownCode(): Boolean {
        val last = (onDemandNavia.read(LAST_CODE_KEY) as? com.nyx.nyxchat.domain.model.Result.Success)?.data?.takeIf { it.isNotBlank() } ?: return true
        val revoked = revokeInviteCode(last)
        // Forgotten once its record is gone; a record that could not be removed stays the one to try again
        val gone = readPendingConnection(last, onDemandNavia).let { it.isSuccess && it.getOrNull() == null }
        if (gone) ledgerMutex.withLock { onDemandNavia.remove(LAST_CODE_KEY) }
        return revoked
    }

    /** Drops the slot of [id]; one the mediator could not be asked about is remembered and dropped again on the next connect. True when it is gone or no retry will help. */
    private suspend fun dropSlotOrQueue(did: String, id: String): Boolean {
        val dropped = slotDirectory.drop(did, id)
        if (dropped is SlotResult.Ok || (dropped is SlotResult.Failed && dropped.permanent)) return dropped is SlotResult.Ok
        ledgerMutex.withLock {
            val queued = readSlotDrops(onDemandNavia) ?: return false
            writeSlotDrops(queued.filterNot { it.id == id } + SlotDrop(id, did, System.currentTimeMillis()), onDemandNavia)
        }
        return false
    }

    /** Asks again for each slot a revoke could not drop; one the mediator answers for, or that is past its 24 hours, leaves the list. Reads only an open store. */
    private suspend fun retrySlotDrops() {
        try {
            val queued = ledgerMutex.withLock { readSlotDrops(openNaviaOnly) }.orEmpty()
            if (queued.isEmpty()) return
            val now = System.currentTimeMillis()
            val finished = queued.filter { drop ->
                if (now - drop.at > AppConstants.Invite.CODE_TTL_MS) return@filter true
                val result = slotDirectory.drop(drop.did, drop.id)
                result is SlotResult.Ok || (result is SlotResult.Failed && result.permanent)
            }.map { it.id }.toSet()
            if (finished.isEmpty()) return
            ledgerMutex.withLock {
                val current = readSlotDrops(openNaviaOnly) ?: return
                writeSlotDrops(current.filterNot { it.id in finished }, openNaviaOnly)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "Could not retry the slot drops: ${e.javaClass.simpleName}")
        }
    }

    /** A slot a drop could not reach: its id and the DID whose link it is dropped on. */
    private class SlotDrop(val id: String, val did: String, val at: Long)

    /** The queue, or null when the store could not be read: writing back an empty list then would lose it. */
    private suspend fun readSlotDrops(navia: AcceptNavia): List<SlotDrop>? {
        val raw = when (val result = navia.read(SLOT_DROPS_KEY)) {
            is com.nyx.nyxchat.domain.model.Result.Success -> result.data
            else -> return null
        }
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val array = JSONObject(raw).getJSONArray(FIELD_ENTRIES)
            (0 until array.length()).map {
                val entry = array.getJSONObject(it)
                SlotDrop(entry.getString("id"), entry.getString("did"), entry.getLong(FIELD_TIMESTAMP))
            }
        } catch (e: org.json.JSONException) {
            Logger.w(TAG, "The slot drop list is not readable")
            emptyList()
        }
    }

    private suspend fun writeSlotDrops(drops: List<SlotDrop>, navia: AcceptNavia) {
        val array = JSONArray()
        drops.forEach { array.put(JSONObject().put("id", it.id).put("did", it.did).put(FIELD_TIMESTAMP, it.at)) }
        putKey(navia, SLOT_DROPS_KEY, JSONObject().put(FIELD_ENTRIES, array).toString())
    }

    private suspend fun putLedgerKey(key: String, value: String): Boolean = ledgerMutex.withLock { putKey(onDemandNavia, key, value) }

    /** Writes [value] under [key], whether or not the key exists yet. */
    private suspend fun putKey(navia: AcceptNavia, key: String, value: String): Boolean {
        val existing = (navia.read(key) as? com.nyx.nyxchat.domain.model.Result.Success)?.data
        val written = if (existing == null) navia.insert(key, value) else navia.update(key, value)
        return written is com.nyx.nyxchat.domain.model.Result.Success
    }

    override suspend fun recordCodeRequest(nonce: String, senderDid: String, note: String?): Boolean = acceptMutex.withLock {
        // A store that fails is not a refusal: it throws, so the frame that carries the request is kept
        val pending = readPendingConnection(nonce, onDemandNavia).getOrThrow()?.takeIf { it.isCode && !it.declined } ?: return@withLock false
        when (pending.requestedBy) {
            senderDid -> true
            null -> {
                val written = onDemandNavia.update(nonce, serializePendingConnection(pending.copy(requestedBy = senderDid, requestNote = note)))
                if (written is com.nyx.nyxchat.domain.model.Result.Error) throw written.exception
                true
            }
            else -> false
        }
    }

    override suspend fun declineCodeRequest(nonce: String) {
        acceptMutex.withLock {
            val pending = readPendingConnection(nonce, onDemandNavia).getOrNull()?.takeIf { it.isCode } ?: return
            onDemandNavia.update(nonce, serializePendingConnection(pending.copy(declined = true)))
        }
    }

    /**
     * Accepts one invitation at a time, under [acceptMutex].
     *
     * The re-check of the pending connection and the burn of its nonce both run under the lock, so two accepts of the
     * same nonce running side by side would both pass the check and both send an INVITE-ACCEPT and
     * create a conversation. Under the lock the second one sees the burned nonce and is rejected
     * with [InvitationRejectionReason.UNKNOWN_NONCE], or lands on the conversation the first one
     * committed.
     *
     * The lock spans the mediator's confirmation of the INVITE-ACCEPT
     * ([WebSocketRepository.sendRoutedAndConfirm]): at most
     * [AppConstants.WebSocket.SEND_WAIT_FOR_AUTH_MS] for the socket plus
     * [AppConstants.WebSocket.SEND_CONFIRM_TIMEOUT_MS] for the confirmation, plus two Navia
     * packs. Its callers are the accept modal, one invitation at a time, and
     * [resumeUnconfirmedAccepts] after each authenticated connect and after each accept left
     * unfinished, its INVITE-ACCEPT possibly out, on a socket that stays up
     * ([unconfirmedAccepts]). A second accept of the same nonce waits, then either sees the burned
     * nonce or, when the first went unconfirmed, runs as the retry it is. The pending-index sweep
     * also takes this lock, and skips rather than waits.
     */
    override suspend fun acceptInvitation(request: AcceptInvitationRequest): AcceptInvitationResult = acceptMutex.withLock {
        acceptInvitationLocked(request, onDemandNavia).also { result ->
            if (result is AcceptInvitationResult.Success) dropAnsweredInvitations(request.inviteId)
        }
    }

    /**
     * Finishes each accept recorded by [recordAcceptInFlight] and still on its pending connection,
     * as [acceptInvitation] does and under the same lock. Reads the pending index like
     * [pendingInviteDids], so it writes nothing but what an accept writes. Logs counts only. Each
     * accept it commits is handed to `onCommitted` right away, the way the modal's caller learns of
     * its own: that conversation has just gone active.
     *
     * A recorded accept is finished for [AppConstants.Invite.UNCONFIRMED_ACCEPT_TTL_MS] from when
     * it was recorded ([PendingConnection.hasLiveAccept]), past its record's own time: the scanner
     * went live the moment the INVITE-ACCEPT reached it, whatever this device saw of that.
     *
     * This runs in the background, on each authenticated connection, and the app lock closes
     * Navia on its way to the login screen. So it returns at once while the socket is not
     * connected, since nothing could be confirmed, and every Navia call it makes runs on an open
     * Navia only ([openNaviaOnly]): the reads of the index and the records, the INVITE-ACCEPT's
     * pack and the writes that commit it. A pass whose own Navia call finds Navia
     * closed stops there. It writes nothing more and sends no retry cue ([unconfirmedAccepts]);
     * every accept it had not finished stays recorded as it was, for the next authenticated
     * connection. An accept the mediator does not ACK ([WebSocketRepository.sendRoutedAndConfirm]),
     * a NACK included, reads as an unconfirmed send and cues one more pass; only `gone` ends it
     * ([endAcceptToNobody]).
     * One that Navia closed on after its conversation went ACTIVE is finished then without a
     * second send.
     */
    override suspend fun resumeUnconfirmedAccepts(onCommitted: (conversationId: String) -> Unit): Int {
        // Nothing to confirm on a dead socket and no mailbox link; the store stays unread
        if (!webSocketRepository.canSendFrom(null)) return 0
        // Rides on the same connect: the slots a revoke could not drop are dropped again
        retrySlotDrops()
        // An accept sent from a held mailbox is resumed by that mailbox's link, not beside those of other chats
        return resumeAccepts(onCommitted) { webSocketRepository.canSendFrom(it) && !mailboxes.holds(it) }
    }

    override suspend fun resumeUnconfirmedAcceptsFrom(mailboxDid: String, onCommitted: (conversationId: String) -> Unit): Int = resumeAccepts(onCommitted) { mailboxes.takes(it, mailboxDid) }

    private suspend fun resumeAccepts(onCommitted: (conversationId: String) -> Unit, sendsFrom: suspend (did: String) -> Boolean): Int {
        var committed = 0
        try {
            val now = System.currentTimeMillis()
            val unconfirmed = possiblyLiveIndexEntries(now, openNaviaOnly)
                .mapNotNull { (entryNonce, _) ->
                    readPendingConnection(entryNonce, openNaviaOnly).getOrNull()?.let { entryNonce to it }
                }
                .filter { (_, pending) -> pending.hasLiveAccept(now) && sendsFrom(pending.myPairwiseDid) }
            if (unconfirmed.isEmpty()) return 0

            for ((entryNonce, pending) in unconfirmed) {
                val request = AcceptInvitationRequest(
                    inviteId = entryNonce,
                    senderDid = pending.acceptedSenderDid.orEmpty(),
                    senderName = pending.acceptedSenderName.orEmpty(),
                    receiverDid = pending.myPairwiseDid,
                )
                val result = acceptMutex.withLock { acceptInvitationLocked(request, openNaviaOnly) }
                if (result is AcceptInvitationResult.Success) {
                    committed++
                    // Before the next accept's first suspension, so a cancellation there cannot
                    // lose this one.
                    onCommitted(result.conversationId)
                }
            }
            val message = "Resumed $committed of ${unconfirmed.size} unconfirmed invite accept(s)"
            if (committed == unconfirmed.size) Logger.i(TAG, message) else Logger.w(TAG, message)
        } catch (e: NaviaClosedException) {
            Logger.i(TAG, "Navia is closed - unconfirmed invite accepts left for the next connection")
        }
        return committed
    }

    /**
     * One accept, under [acceptMutex], with every Navia call it makes going through [navia].
     *
     * Through [openNaviaOnly] a closed Navia ends it with [NaviaClosedException], thrown on to the
     * caller rather than returned as a failure: whatever it had not done yet stays undone, and no
     * retry cue goes out.
     */
    private suspend fun acceptInvitationLocked(
        request: AcceptInvitationRequest,
        navia: AcceptNavia,
    ): AcceptInvitationResult {
        // Set once the INVITE-ACCEPT may be out. From then on the scanner may be live on it, so
        // every way this accept ends unfinished asks for a retry (unconfirmedAcceptSignals): on a
        // socket that stays up, the next connect can be hours away.
        var mayBeOut = false
        var holdsMainSocket = false
        return try {
            Logger.i(INVITE_FLOW_TAG, "🎯 ACCEPTING INVITATION")

            // Re-check the invitation against the pending connection we minted.
            // ProcessIncomingInvitationUseCase already rejected unsolicited INVITEs, but accepting
            // is the irreversible step so it re-verifies rather than trusting its caller.
            val pending = readPendingConnection(request.inviteId, navia).getOrNull()
            if (pending == null) {
                // The accept may have been committed since the modal showed this invitation, by
                // resumeUnconfirmedAccepts after a reconnect. Accepting it again is the same accept.
                committedAcceptFor(request)?.let { conversationId ->
                    Logger.i(INVITE_FLOW_TAG, "Invitation already accepted - its conversation exists")
                    return AcceptInvitationResult.Success(conversationId, alreadyAccepted = true)
                }
                Logger.w(INVITE_FLOW_TAG, "⚠️ Refusing accept - no pending connection for this nonce")
                return AcceptInvitationResult.Rejected(InvitationRejectionReason.UNKNOWN_NONCE)
            }
            acceptRefusal(request, pending)?.let { return it }

            // An accept the mediator confirmed and that went ACTIVE, but whose nonce was never
            // burned (the process died in between), needs no second INVITE-ACCEPT. The process
            // may have died before the contact was stored, so that is done again first.
            committedAcceptFor(request)?.let { conversationId ->
                Logger.i(INVITE_FLOW_TAG, "Invitation already accepted - burning its nonce")
                storeContact(conversationId, request)
                val kept = foldParkedMerge(request.inviteId, conversationId, navia)
                newContactRings.contactActive(kept)
                keepInviteMark(request.receiverDid)
                removePendingConnection(request.inviteId, navia)
                return AcceptInvitationResult.Success(kept, alreadyAccepted = true)
            }

            // This is the DID we generated when creating the QR code
            val myPairwiseDid = request.receiverDid
            Logger.d(INVITE_FLOW_TAG, "  🔑 Using my pairwise DID from INVITE: ${redact(myPairwiseDid)}")

            val myName = userRepository.getCurrentUser()?.displayName ?: run {
                Logger.e(INVITE_FLOW_TAG, "❌ No user profile found")
                return AcceptInvitationResult.Failed("No user profile found")
            }

            // The accept cannot go without the mediator: with no connection it says so now, before
            // anything is packed, instead of after the wait a send gets. A mailbox DID answers on its own
            // link, which dials for it, so it does not wait for the main socket
            val onMailbox = webSocketRepository.hasMailboxRoute(myPairwiseDid)
            if (!onMailbox) {
                holdsMainSocket = true
                mainSocket.get().bringUpIfUnwanted()
            }
            if (!onMailbox && !webSocketRepository.awaitConnected(AppConstants.WebSocket.NETWORK_ACTION_GRACE_MS)) {
                Logger.e(INVITE_FLOW_TAG, "❌ WebSocket not connected - invitation left acceptable")
                return AcceptInvitationResult.NeedsConnection
            }

            Logger.i(INVITE_FLOW_TAG, "📤 SENDING INVITE-ACCEPT MESSAGE...")
            // What this attempt claims, and what activateAccepted verifies, comes from the one pending record read above
            val shown = !pending.exported
            val packed = when (val p = packAccept(request, pending, myName, shown, navia)) {
                is PackedAccept.Ready -> p
                is PackedAccept.Refused -> return p.failure
            }

            // A send inside a reconnect window waits for the socket, like every other user-driven send.
            if (!onMailbox && !webSocketRepository.awaitConnected(AppConstants.WebSocket.SEND_WAIT_FOR_AUTH_MS)) {
                Logger.e(INVITE_FLOW_TAG, "❌ WebSocket not connected - invitation left acceptable")
                return AcceptInvitationResult.Failed("WebSocket not connected")
            }

            // Record the accept before anything leaves, so an unconfirmed one survives
            // an Ignore and a process death, and finish it later from that record.
            val conversationId = recordAcceptInFlight(request, pending, myName, navia)
                ?: return AcceptInvitationResult.Failed("Could not record the accept")

            // Nothing is committed until the mediator confirms it handled the
            // INVITE-ACCEPT. A frame OkHttp queued on a socket that then dropped never reaches the
            // scanner; committing anyway left this side ACTIVE with the nonce burned while the
            // scanner stayed PENDING for good, its hidden row catching every message we send.
            // Unconfirmed, the hidden row, the record and the nonce stay: the user can accept
            // again, and resumeUnconfirmedAccepts sends it again after the next authenticated
            // connect. The scanner applies an accept once, so a repeat that did get through
            // changes nothing.
            Logger.i(INVITE_FLOW_TAG, "📡 SENDING INVITE-ACCEPT, AWAITING THE MEDIATOR...")
            mayBeOut = true
            val answer = sendPaidAccept(packed.frame, request)
            val requesterGone = answer is AckResult.Nacked && answer.code == NackCode.GONE
            if (requesterGone && endAcceptToNobody(request, conversationId, navia)) {
                Logger.w(INVITE_FLOW_TAG, "⚠️ Refusing accept - nothing receives on the requester's DID any more")
                return AcceptInvitationResult.Rejected(InvitationRejectionReason.REQUESTER_GONE)
            }
            // A requester that is gone but was reached before has the chat, so it is ours too
            val unconfirmed = if (requesterGone) null else unconfirmedReason(answer)
            if (unconfirmed != null) {
                Logger.w(INVITE_FLOW_TAG, "INVITE-ACCEPT not confirmed by the mediator ($unconfirmed) - kept for a retry")
                unconfirmedAcceptSignals.tryEmit(Unit)
                return AcceptInvitationResult.Failed("INVITE-ACCEPT not confirmed by the mediator")
            }
            Logger.i(INVITE_FLOW_TAG, "✅ INVITE-ACCEPT HANDLED BY THE MEDIATOR")

            // The conversation goes ACTIVE (visible), once. A row already ACTIVE counts.
            val activated = activateAccepted(conversationId, shown)
            if (!activated) {
                // Deliberately leaves the record and nonce intact: the retry finds or creates the
                // row again, and burning the nonce here would strand an accept the scanner has.
                Logger.e(INVITE_FLOW_TAG, "❌ Confirmed INVITE-ACCEPT, but its conversation could not be activated")
                unconfirmedAcceptSignals.tryEmit(Unit)
                return AcceptInvitationResult.Failed("Could not activate the conversation")
            }
            Logger.i(INVITE_FLOW_TAG, "✅ CONVERSATION ACTIVE")

            // Record the person we just paired with, so they appear in Contacts.
            storeContact(conversationId, request)

            // Burn the nonce, and the accept recorded with it, so the same QR code cannot
            // be replayed against us.
            // A contact-merge that came before the row was ACTIVE is done now, before the record that holds it is burned
            val kept = foldParkedMerge(request.inviteId, conversationId, navia)
            newContactRings.contactActive(kept)
            keepInviteMark(request.receiverDid)
            removePendingConnection(request.inviteId, navia)
            if (!pending.isCode) dropKnownTags(myPairwiseDid, request.inviteId)

            Logger.i(INVITE_FLOW_TAG, "🎉 INVITATION ACCEPTED SUCCESSFULLY!")
            AcceptInvitationResult.Success(kept)
        } catch (e: CancellationException) {
            throw e
        } catch (e: NaviaClosedException) {
            // Only openNaviaOnly throws it: the app lock or a logout closed Navia under the resume.
            // No retry cue, since the next authenticated connection resumes this accept anyway.
            throw e
        } catch (e: Exception) {
            Logger.e(INVITE_FLOW_TAG, "❌ Failed to accept invitation: ${e.javaClass.simpleName}")
            if (mayBeOut) unconfirmedAcceptSignals.tryEmit(Unit)
            AcceptInvitationResult.Failed("Failed to accept the invitation: ${e.javaClass.simpleName}")
        } finally {
            if (holdsMainSocket) releaseMainSocket()
        }
    }

    /** The accept has ended whichever way it did, and a failure here does not change that. */
    private suspend fun releaseMainSocket() {
        try {
            mainSocket.get().stopDraining()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "The main socket was not settled after an accept: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Ends the accept of [request], whose sender's DID the mediator does not know: no retry can
     * reach it. The code is spent with it, unless another scan of the code still waits for an answer.
     *
     * @return false when an earlier send of this accept did reach the sender, which wrote back or
     *   asked to merge the chat before it left; nothing is ended then
     */
    private suspend fun endAcceptToNobody(request: AcceptInvitationRequest, conversationId: String, navia: AcceptNavia): Boolean {
        val pending = readPendingConnection(request.inviteId, navia).getOrNull() ?: return false
        if (pending.mergeInto != null || !messageRepository.removeEmptyPendingDirect(conversationId)) return false

        pendingInvitationDao.delete(request.inviteId, request.senderDid)
        if (pendingInvitationDao.observeAll().first().any { it.inviteId == request.inviteId }) {
            val unanswered = pending.copy(acceptedSenderDid = null, acceptedSenderName = null, acceptedAt = null)
            navia.update(key = request.inviteId, value = serializePendingConnection(unanswered))
            return true
        }
        removePendingConnection(request.inviteId, navia)
        if (!pending.isCode) dropKnownTags(pending.myPairwiseDid, request.inviteId)
        withdraw(pending.myPairwiseDid)
        return true
    }

    override suspend fun markExported(nonce: String): Boolean = acceptMutex.withLock {
        val pending = readPendingConnection(nonce, onDemandNavia).fold(onSuccess = { it }, onFailure = { return@withLock false })
            ?: return@withLock true
        if (pending.exported || pending.acceptedSenderDid != null) return@withLock true
        onDemandNavia.update(key = nonce, value = serializePendingConnection(pending.copy(exported = true))) is com.nyx.nyxchat.domain.model.Result.Success
    }

    override suspend fun shownCodes(): List<ShownCode> {
        val now = System.currentTimeMillis()
        return possiblyLiveIndexEntries(now, onDemandNavia)
            .mapNotNull { (entryNonce, _) -> readPendingConnection(entryNonce, onDemandNavia).getOrNull() }
            .filter { !it.isCode && !it.exported && (now - it.createdAt <= AppConstants.Invite.PENDING_CONNECTION_TTL_MS || it.hasLiveAccept(now)) }
            .map { ShownCode(it.nonce, it.myPairwiseDid) }
    }

    override suspend fun findPendingConnection(nonce: String): PendingConnection? = readPendingConnection(nonce, onDemandNavia).getOrThrow()

    /**
     * Filters the index by its own timestamp before reading any record
     * ([possiblyLiveIndexEntries]). Expired entries leave the index only through
     * [sweepExpiredInvites], run by an invite and by a connection that lists `push/1`, so against
     * any other mediator they can pile up between invites, and each record read is a secure-store
     * round trip on every reconnect. The record-level [PendingConnection.isLive] check stays as
     * well: the record's timestamps are the ones an INVITE and an accept are judged by.
     *
     * No sweep here: this is a read, and the sweep's caller decides when deletes may run.
     */
    override suspend fun pendingInviteDids(): List<String> {
        val now = System.currentTimeMillis()
        return possiblyLiveIndexEntries(now, onDemandNavia)
            .mapNotNull { (entryNonce, _) -> readPendingConnection(entryNonce, onDemandNavia).getOrNull() }
            .filter { it.isLive(now) }
            .map { it.myPairwiseDid }
            .distinct()
    }

    override suspend fun waitingInviteDids(): List<String> {
        val now = System.currentTimeMillis()
        return possiblyLiveIndexEntries(now, onDemandNavia)
            .mapNotNull { (entryNonce, _) -> readPendingConnection(entryNonce, onDemandNavia).getOrNull() }
            .filter { now - it.createdAt > AppConstants.Invite.INVITE_KEY_TTL_MS && it.acceptedSenderDid == null }
            .map { it.myPairwiseDid }
    }

    /** The nonces whose request is stored and waits for our answer. */
    private suspend fun requestedNonces(): Set<String> = pendingInvitationDao.observeAll().first().map { it.inviteId }.toSet()

    override fun markInvites() {
        scope.launch {
            try {
                val open = openInvites()
                if (open.isNotEmpty()) pay.fundInvites(open)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "The open invites were not marked: ${e.javaClass.simpleName}")
            }
        }
    }

    /** Read on an open Navia only: a lock ends it, and never opens it again. */
    private suspend fun openInvites(): List<OpenInvite> {
        val now = System.currentTimeMillis()
        return possiblyLiveIndexEntries(now, openNaviaOnly)
            .mapNotNull { (entryNonce, _) -> readPendingConnection(entryNonce, openNaviaOnly).getOrNull() }
            .filter { (now <= it.answeredUntil || it.hasLiveAccept(now)) && !it.declined }
            .map { OpenInvite(it.myPairwiseDid, until = it.writtenToUntil(now), made = it.createdAt) }
    }

    /** Best effort: the accept has committed, and a mark that is not kept is paid for again next month. */
    private suspend fun keepInviteMark(did: String) {
        try {
            pay.keepInviteMark(did)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "The mark of an accepted invite was not kept: ${e.javaClass.simpleName}")
        }
    }

    override suspend fun parkMerge(ourDid: String, peerDid: String, oldChatId: String): Boolean {
        val now = System.currentTimeMillis()
        for ((entryNonce, _) in possiblyLiveIndexEntries(now, onDemandNavia)) {
            val pending = readPendingConnection(entryNonce, onDemandNavia).getOrNull() ?: continue
            if (pending.myPairwiseDid != ourDid || pending.acceptedSenderDid != peerDid) continue
            return onDemandNavia.update(key = entryNonce, value = serializePendingConnection(pending.copy(mergeInto = oldChatId))) is com.nyx.nyxchat.domain.model.Result.Success
        }
        return false
    }

    /** The chat the accept of [nonce] was told to fold into, read before its record is burned, and done now that the chat is active; the chat that stays, or [conversationId]. */
    private suspend fun foldParkedMerge(nonce: String, conversationId: String, navia: AcceptNavia): String {
        val oldChatId = readPendingConnection(nonce, navia).getOrNull()?.mergeInto ?: return conversationId
        return contactVerification.foldInto(conversationId, oldChatId) ?: conversationId
    }

    override suspend fun pendingInviteDidsStrict(): List<String> {
        val now = System.currentTimeMillis()
        return readPendingIndexStrict(onDemandNavia)
            .filter { (_, createdAt) -> now - createdAt <= AppConstants.Invite.PENDING_REQUEST_TTL_MS + AppConstants.Invite.UNCONFIRMED_ACCEPT_TTL_MS }
            .mapNotNull { (entryNonce, _) -> readPendingConnection(entryNonce, onDemandNavia).getOrThrow() }
            .filter { it.isLive(now) }
            .map { it.myPairwiseDid }
            .distinct()
    }

    override suspend fun expiredInviteDidsStrict(): List<String> {
        val now = System.currentTimeMillis()
        return readPendingIndexStrict(onDemandNavia)
            .mapNotNull { (entryNonce, _) -> readPendingConnection(entryNonce, onDemandNavia).getOrThrow() }
            .filterNot { it.isLive(now) }
            .map { it.myPairwiseDid }
            .distinct()
    }

    /**
     * Also asks for the deleted offer's DID to be advertised again as it now stands: with no
     * conversation on it, the closing advertise of a revoked invite (`docs/protocols/push.md`, "Advertise attributes and hints").
     */
    override suspend fun deletePendingConnection(nonce: String): kotlin.Result<Unit> {
        val pending = readPendingConnection(nonce, onDemandNavia).getOrNull()
        val pairwiseDid = pending?.myPairwiseDid
        return removePendingConnection(nonce, onDemandNavia).onSuccess {
            if (pending?.isCode == false) dropKnownTags(pending.myPairwiseDid, nonce)
            pairwiseDid?.let { withdraw(it) }
            // A scan of this code stored for the accept modal can only fail now
            dropAnsweredInvitations(nonce)
        }
    }

    /**
     * Removes every pending connection past its time, along with its index entry, except one
     * holding an accept that can still be finished ([PendingConnection.hasLiveAccept]): that
     * scanner may already be live, and [resumeUnconfirmedAccepts] still needs the record. A record
     * whose read fails is kept too, since it may hold such an accept; a later sweep judges it.
     *
     * The Navia store has no "list a category" call, so the repository keeps its own index of
     * issued nonces. Without it these records accumulate for the life of the install, each one
     * holding a pairwise DID.
     *
     * Skipped while an accept runs. The sweep reads a record, then deletes it; an accept recorded
     * on it in between (one that passed its expiry check just in time) would be deleted
     * with it, and never resumed. The next sweep takes it instead.
     *
     * Each removed offer's DID goes to [MediatorAuthAdvertiser.advertiseLater], which sends the
     * closing advertise on a connection that lists `push/1` and nothing on any other.
     */
    override suspend fun storePendingInvitation(invitation: ConnectionInvitation): Boolean = pendingInvitationDao.insert(
        PendingInvitationEntity(
            inviteId = invitation.inviteId,
            senderDid = invitation.senderDid,
            senderName = invitation.senderName,
            receiverDid = invitation.receiverDid,
            receivedAt = invitation.timestamp,
        ),
    ) != -1L

    override fun observePendingInvitations(): Flow<List<ConnectionInvitation>> = flow {
        dropUnanswerableInvitations()
        emitAll(
            pendingInvitationDao.observeAll().endOnLock().map { rows ->
                rows.map { row ->
                    // What only the record of a word code knows: the request's note, and that it came to a code
                    val code = readPendingConnection(row.inviteId, onDemandNavia).getOrNull()?.takeIf { it.isCode }
                    ConnectionInvitation(
                        inviteId = row.inviteId,
                        senderName = row.senderName,
                        senderDid = row.senderDid,
                        receiverDid = row.receiverDid,
                        timestamp = row.receivedAt,
                        note = code?.requestNote,
                        fromCode = code != null,
                    )
                }
            },
        )
    }

    /** Drops each stored invitation whose record is gone or past its time; one whose record could not be read stays. */
    private suspend fun dropUnanswerableInvitations() {
        val now = System.currentTimeMillis()
        for (row in pendingInvitationDao.observeAll().first()) {
            readPendingConnection(row.inviteId, onDemandNavia).onSuccess { pending ->
                if (pending == null || pending.isExpiredFor(row.senderDid, now)) pendingInvitationDao.delete(row.inviteId, row.senderDid)
            }
        }
    }

    override suspend fun removePendingInvitation(inviteId: String, senderDid: String) {
        pendingInvitationDao.delete(inviteId, senderDid)
    }

    override suspend fun sweepExpiredInvites() {
        if (!acceptMutex.tryLock()) {
            Logger.d(TAG, "Accept in progress - pending-connection sweep left for the next one")
            return
        }
        try {
            indexMutex.withLock {
                val now = System.currentTimeMillis()
                val entries = readPendingIndex(onDemandNavia)
                if (entries.isEmpty()) return

                val (pastTtl, live) = entries.partition { (_, createdAt) ->
                    now - createdAt > AppConstants.Invite.PENDING_REQUEST_TTL_MS
                }
                if (pastTtl.isEmpty()) return

                val expiredDids = mutableListOf<String>()
                val (kept, expired) = pastTtl.partition { (entryNonce, _) ->
                    readPendingConnection(entryNonce, onDemandNavia).fold(
                        onSuccess = { pending ->
                            val keep = pending?.isLive(now) == true
                            if (!keep) pending?.myPairwiseDid?.let(expiredDids::add)
                            keep
                        },
                        onFailure = { true },
                    )
                }
                if (expired.isEmpty()) return

                for ((expiredNonce, _) in expired) {
                    onDemandNavia.remove(expiredNonce)
                    dropAnsweredInvitations(expiredNonce)
                }
                writePendingIndex(live + kept, onDemandNavia)
                Logger.d(TAG, "Swept ${expired.size} expired pending connection(s)")
                // An expired invite counts as deleted: its DID is advertised as it now stands, the
                // closing advertise when nothing receives on it (docs/protocols/push.md, "Advertise attributes and hints")
                expiredDids.forEach { withdraw(it) }
            }
        } finally {
            acceptMutex.unlock()
        }
    }

    override suspend fun dropUnansweredInvites(since: Long, receivedOn: suspend (did: String) -> Boolean): List<String> {
        if (!acceptMutex.tryLock()) return emptyList()
        try {
            val requested = requestedNonces()
            val unanswered = possiblyLiveIndexEntries(System.currentTimeMillis(), onDemandNavia)
                .mapNotNull { (entryNonce, _) -> readPendingConnection(entryNonce, onDemandNavia).getOrNull() }
                .filter { it.answeredUntil < since && it.acceptedSenderDid == null && it.nonce !in requested && receivedOn(it.myPairwiseDid) }
            return unanswered.filter { removePendingConnection(it.nonce, onDemandNavia).isSuccess }.map {
                receiveDids.discard(it.myPairwiseDid)
                it.myPairwiseDid
            }
        } finally {
            acceptMutex.unlock()
        }
    }

    /** Adds [nonce] to the index of issued pending connections. */
    private suspend fun indexPendingConnection(nonce: String, createdAt: Long) {
        indexMutex.withLock {
            val entries = readPendingIndex(onDemandNavia).filterNot { it.first == nonce } + (nonce to createdAt)
            writePendingIndex(entries, onDemandNavia)
        }
    }

    /** Drops [nonce] from the index without touching the record itself. */
    internal suspend fun unindexPendingConnection(nonce: String, navia: AcceptNavia) {
        indexMutex.withLock {
            val entries = readPendingIndex(navia)
            if (entries.none { it.first == nonce }) return
            writePendingIndex(entries.filterNot { it.first == nonce }, navia)
        }
    }

    /**
     * Scanner side: registers our freshly generated pairwise DID with the mediator and waits for
     * the ACK.
     *
     * The wait is not optional. The INVITE that follows is addressed to the inviter's pairwise
     * DID and routed by the mediator; if it arrives before the mediator has stored *our* pairwise
     * DID, the reply path does not exist yet and the pairing silently fails.
     *
     * [MediatorAuthAdvertiser] owns the AUTH shape, the ACK correlation and the timeout; this
     * method adapts its domain result to the `kotlin.Result` the invite flow speaks.
     */
    /** [did] is no longer wanted: its closing advertise is sent, and a mailbox is closed on the mediator. */
    override suspend fun withdrawInviteDid(did: String) = withdraw(did)

    private suspend fun withdraw(did: String) {
        mediatorAuthAdvertiser.advertiseLater(did)
        receiveDids.discard(did)
    }

    override suspend fun takeInviteCode(code: ByteArray, via: String, claim: ByteArray): CodeTake {
        var keys: SlotKeys? = null
        try {
            keys = slotCodec.locate(code)
            return when (val taken = slotDirectory.take(keys.id, claim, via)) {
                is SlotResult.Ok -> {
                    val opened = slotCodec.open(code, keys, taken.value)
                    try {
                        opened?.let { InviteCodePayload.parse(it) }?.let { CodeTake.Taken(it.did, it.nonce, it.keys, it.kem) } ?: CodeTake.Invalid
                    } finally {
                        opened?.fill(0)
                    }
                }
                SlotResult.Gone -> CodeTake.Invalid
                is SlotResult.RateLimited -> CodeTake.RateLimited(taken.retryAfterS)
                is SlotResult.Failed -> CodeTake.Unavailable
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The claim is the caller's, so the same code can be tried again with it; the type only is logged
            Logger.w(TAG, "A code could not be taken: ${e.javaClass.simpleName}")
            return CodeTake.Unavailable
        } catch (e: OutOfMemoryError) {
            // The 64 MiB of an Argon2 run on a phone that has none to spare
            Logger.w(TAG, "A code could not be taken: out of memory")
            return CodeTake.Unavailable
        } finally {
            keys?.idBytes?.fill(0)
            keys?.key?.fill(0)
        }
    }

    override suspend fun sendAuthMessage(myDid: String, contactDid: String): kotlin.Result<String> = when (
        // Our DID on the PENDING DIRECT row the scan creates: class `connection` (docs/protocols/push.md, "Advertise attributes and hints")
        val advertised = mediatorAuthAdvertiser.advertise(myDid, AdvertiseRequest.Opening(DidClass.CONNECTION))
    ) {
        is com.nyx.nyxchat.domain.model.Result.Success -> kotlin.Result.success("AUTH message sent")
        is com.nyx.nyxchat.domain.model.Result.Error -> kotlin.Result.failure(advertised.exception)
        is com.nyx.nyxchat.domain.model.Result.Loading ->
            kotlin.Result.failure(Exception("Unexpected loading state"))
    }

    override suspend fun sendInviteMessage(
        myDid: String,
        contactDid: String,
        nonce: String,
        contactName: String,
        keys: InviteKeys,
        kem: ByteArray?,
        note: String?,
    ): kotlin.Result<String> {
        return try {
            // The code holds the fingerprint of the inviter's ML-KEM key: fetch the key and check it
            // before anything is sent. A missing or different key is a code that is no longer valid.
            // A word code carried the key itself, which the caller already checked against the fingerprint.
            val bundle = if (kem != null) {
                keys.bundleWith(kem) ?: return kotlin.Result.failure(InviteKeyUnavailableException(permanent = true))
            } else {
                when (val fetched = keyDirectory.fetch(contactDid, via = myDid)) {
                    is KeyResult.Failed -> return kotlin.Result.failure(InviteKeyUnavailableException(fetched.permanent))
                    is KeyResult.Ok -> keys.bundleWith(fetched.value) ?: return kotlin.Result.failure(InviteKeyUnavailableException(permanent = true))
                }
            }
            // The INVITE is the first message of the Olm session: it is the pre-key message
            val started = naviaRepository.startRatchetSession(myDid, contactDid, bundle)
            if (started !is com.nyx.nyxchat.domain.model.Result.Success) {
                return kotlin.Result.failure(Exception("Failed to start the ratchet session"))
            }
            Logger.i(INVITE_FLOW_TAG, "🚀 SENDING INVITE MESSAGE")
            Logger.d(INVITE_FLOW_TAG, "  📤 From: ${redact(myDid)}")
            Logger.d(INVITE_FLOW_TAG, "  📥 To: ${redact(contactDid)}")

            val messageId = UUID.randomUUID().toString()
            val inviteMessage = JSONObject().apply {
                put("id", messageId)
                put("type", DidCommTypes.INVITE)
                put("from", myDid)
                put("to", JSONArray().put(contactDid))
                put(
                    "body",
                    JSONObject().apply {
                        put("nonce", nonce)
                        put("ime", contactName) // "ime" means "name" in Serbian
                        if (!note.isNullOrBlank()) put("note", note)
                    },
                )
            }

            // Pack and send message
            Logger.i(INVITE_FLOW_TAG, "📦 PACKING MESSAGE...")

            val pack: suspend () -> com.nyx.nyxchat.domain.model.Result<RoutedFrame> = {
                naviaRepository.packRouted(
                    message = inviteMessage.toString(),
                    senderDID = myDid,
                    recipientDID = contactDid,
                )
            }
            when (val packResult = pack()) {
                is com.nyx.nyxchat.domain.model.Result.Success -> {
                    val routedFrame = packResult.data
                    Logger.i(INVITE_FLOW_TAG, "✅ PACKED SUCCESSFULLY")
                    Logger.d(INVITE_FLOW_TAG, "  📦 $routedFrame")

                    if (routedFrame.via == null && !webSocketRepository.isConnected.value) {
                        Logger.e(INVITE_FLOW_TAG, "❌ WebSocket not connected")
                        return kotlin.Result.failure(Exception("WebSocket not connected"))
                    }

                    // Send the packed message via WebSocket
                    Logger.i(INVITE_FLOW_TAG, "📡 SENDING TO WEBSOCKET...")
                    val deliver: suspend () -> Unit = { webSocketRepository.sendRouted(routedFrame) }
                    try {
                        try {
                            deliver()
                        } catch (e: MediatorNackedException) {
                            if (e.code != NackCode.PAYMENT_REQUIRED) throw e
                            // The mediator wants a mark on the contact: one token buys it, and the INVITE goes out once more
                            val funded = pay.fund(listOf(contactDid), MarkKind.IN, myDid, group = false)
                            if (contactDid in funded.noToken) throw PaymentRequiredException()
                            // The mark could not be set now: the refusal is an ordinary failure, and a later try may work
                            if (contactDid !in funded.funded) throw e
                            deliver()
                        }
                        Logger.i(INVITE_FLOW_TAG, "✅ INVITE SENT TO WEBSOCKET")
                        kotlin.Result.success("INVITE message sent")
                    } catch (e: PaymentRequiredException) {
                        // Kept as its type: the caller opens the paywall for it
                        Logger.i(INVITE_FLOW_TAG, "The INVITE needs a subscription")
                        kotlin.Result.failure(e)
                    } catch (e: SendUnconfirmedException) {
                        // Kept as its type: the caller must not undo what the inviter may already act on
                        Logger.w(INVITE_FLOW_TAG, "INVITE written, not confirmed: ${e.javaClass.simpleName}")
                        kotlin.Result.failure(e)
                    } catch (e: IllegalStateException) {
                        Logger.e(INVITE_FLOW_TAG, "❌ WebSocket disconnected during INVITE send: ${e.javaClass.simpleName}")
                        kotlin.Result.failure(Exception("Connection lost. Please try again."))
                    }
                }
                is com.nyx.nyxchat.domain.model.Result.Error -> {
                    Logger.e(INVITE_FLOW_TAG, "❌ PACK FAILED: ${packResult.exception.javaClass.simpleName}")
                    kotlin.Result.failure(Exception("Failed to pack INVITE message"))
                }
                is com.nyx.nyxchat.domain.model.Result.Loading -> {
                    kotlin.Result.failure(Exception("Unexpected loading state"))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.e(INVITE_FLOW_TAG, "❌ INVITE SEND ERROR: ${e.javaClass.simpleName}")
            kotlin.Result.failure(e)
        }
    }

    override suspend fun fetchKnownTags(codeDid: String, nonce: String, via: String): KnownTags? {
        val locator = KnownTagsBlob.locate(codeDid, nonce)
        val blob = (slotDirectory.get(locator.id, via) as? SlotResult.Ok)?.value ?: return null
        return KnownTagsBlob.open(blob, locator)
    }

    /**
     * Generates a cryptographically secure nonce
     */
    private fun generateSecureNonce(): String {
        val random = SecureRandom()
        val bytes = ByteArray(16) // 128-bit nonce
        random.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }
}
