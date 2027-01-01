package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.backup.BackupResult
import com.nyx.nyxchat.domain.backup.LinkArchive
import com.nyx.nyxchat.domain.control.WireResult
import com.nyx.nyxchat.domain.sync.SentSync
import com.nyx.nyxchat.domain.sync.SyncWire
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.whistle.MailboxHold
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/** Where a link the main device started has got to. The Linked devices screen shows a spinner and Cancel while it [active]. */
enum class LinkStage {
    IDLE,

    /** `link` is on its way or sent; the new device has not answered. */
    WAITING,

    /** The new device answered and the snapshot is being made. */
    PREPARING,

    /** The snapshot is queued and leaving. */
    SENDING,

    /** The snapshot is out; the new device is filing it and making its DIDs. */
    SETTLING,

    /** The link made no progress and was undone; the screen says so once. */
    FAILED,
    ;

    val active: Boolean get() = this != IDLE && this != FAILED
}

/**
 * Links a new device to this account, from the main device (protocol 7.6, "Link code", and 7.7, "Linking, in order").
 *
 * [check] reads the code the new device shows and refuses what the rules refuse, before anything is asked of the user;
 * the screen then asks for the PIN and calls [link]. [link] mints our half of the link pair, starts a session to the new
 * device from the code and sends `link`. The new device answers `link-accept`, which [accepted] takes, and the snapshot
 * follows ([SnapshotSender]). The camera read of the new device's screen is what authenticates its keys.
 *
 * The link goes on in this class's own scope after [link] returns, so leaving the screen does not end it. A watchdog ends it as
 * failed when the new device does not answer, the snapshot stops leaving or the new device does not report its first DID, and
 * [cancel] ends it by hand; both undo the pair, so nothing half-linked stays in the device list. The link is marked on the disk for as
 * long as it runs ([PendingLinkStore]), and [resume] takes it up where the process ended. A device that is on a list is linked: neither
 * a limit nor a cancel undoes it.
 */
@Singleton
class LinkDeviceUseCase @Inject constructor(
    private val env: LinkEnvironment,
    private val transport: LinkTransport,
    private val devices: DeviceBook,
    private val snapshots: SnapshotSender,
    private val outbox: SyncQueue,
    private val roots: RootChats,
    private val lists: DeviceWithdrawal,
    private val pending: PendingLinkStore,
    private val sync: SentSync,
    @ApplicationScope private val scope: CoroutineScope,
    private val mailboxes: MailboxHold = MailboxHold.None,
) {

    private val _stage = MutableStateFlow(LinkStage.IDLE)
    val stage: StateFlow<LinkStage> = _stage.asStateFlow()

    private val current = AtomicReference<OwnDevice?>(null)

    @Volatile private var watch: Job? = null

    /** Held while a link begins or is taken up again, so the two never act on one device. */
    private val beginning = Mutex()

    private val toldNonce = AtomicReference<String?>(null)

    @Volatile private var reported: String? = null

    /** Whether the device being linked mints nothing at join (a Maximum device makes its DIDs later, one at a time), so it has no first DID to report. */
    @Volatile private var joinerAtMaximum = false

    sealed interface Check {
        /** The text is no link code. */
        data object NotACode : Check

        class Refused(val reason: LinkRefusal) : Check

        class Ok(val code: LinkCode) : Check
    }

    sealed interface Outcome {
        data object Linked : Outcome

        class Refused(val reason: LinkRefusal) : Outcome

        /** The new device could not be reached; nothing is left of the attempt. */
        data object Failed : Outcome
    }

    suspend fun check(text: String): Check {
        val code = LinkCodec.parse(text) ?: return Check.NotACode
        val refusal = rulesAgainst(code)
        // What the new device is told of is told by [link], after the PIN: a camera read alone sends it nothing
        return if (refusal == null || refusal in TOLD) Check.Ok(code) else Check.Refused(refusal)
    }

    suspend fun link(code: LinkCode): Outcome {
        rulesAgainst(code)?.let {
            tellRefused(code, it)
            return Outcome.Refused(it)
        }
        return beginning.withLock { begin(code) }
    }

    private suspend fun begin(code: LinkCode): Outcome {
        val ourDid = transport.mintLinkDid() ?: return Outcome.Failed
        // The row comes first, so the device's frames find their pair; the nonce is its id, and what the accept is checked against
        val device = OwnDevice(id = code.nonce, name = "", platform = code.platform, main = false, linkOurDid = ourDid, linkPeerDid = code.did)
        joinerAtMaximum = code.level == PrivacyLevel.MAXIMUM
        if (!mark(device, sent = false)) {
            transport.retire(ourDid, code.did)
            return Outcome.Failed
        }
        current.set(device)
        reported = null
        _stage.value = LinkStage.WAITING
        val sent = try {
            devices.putOwnDevice(device)
            withTimeoutOrNull(LinkCodec.ACCEPT_SECONDS * 1000) {
                if (transport.startSession(ourDid, code.did, code.keys)) {
                    transport.send(LinkFrames.TYPE_LINK, LinkFrames.linkBody(code.nonce, env.deviceName()), ourDid, code.did)
                } else {
                    WireResult.REFUSED
                }
            }
        } catch (e: Exception) {
            withContext(NonCancellable) { undo(device, LinkStage.IDLE) }
            throw e
        }
        if (sent != WireResult.ACKED && sent != WireResult.UNCONFIRMED) {
            undo(device, LinkStage.IDLE)
            return Outcome.Failed
        }
        watch = scope.launch { supervise(device) }
        return Outcome.Linked
    }

    /** Ends the link by hand: the snapshot stops, the pair is dropped and the screen is back to its start. */
    suspend fun cancel() {
        val device = current.get() ?: return
        watch?.cancel()
        if (isOnTheAccount(device)) finish(device) else undo(device, LinkStage.IDLE)
    }

    /**
     * Takes up a link that no watchdog follows any more, since the process ended or its session closed: a device that is on a list is
     * linked, a snapshot that was not queued whole can never be filed, and any other is watched to its end. [up] is what came up, as in
     * [UnlinkRetry.run]: ending a link writes on its pair, which a mailbox allows on its own link only. A link that is beginning is no such
     * link, and the connect that called has more to do than to wait for it.
     */
    suspend fun resume(up: String? = null) {
        if (!beginning.tryLock()) return
        try {
            takeUp(up)
        } finally {
            beginning.unlock()
        }
    }

    private suspend fun takeUp(up: String?) {
        if (watch?.isActive == true) return
        val mark = pending.get() ?: return
        val device = devices.ownDevices().firstOrNull(mark::isOf) ?: return pending.clear()
        if (!mailboxes.reaches(device, up)) return
        current.set(device)
        joinerAtMaximum = mark.atMaximum
        when {
            isOnTheAccount(device) -> finish(device)
            !mark.sent -> fail(device)
            else -> {
                _stage.value = LinkStage.SENDING
                watch = scope.launch { supervise(device) }
            }
        }
    }

    /** The linked device [ownDeviceId] left. The link it was made by is over, where that is still the one under way. */
    fun left(ownDeviceId: String) {
        val device = current.get()?.takeIf { it.id == ownDeviceId } ?: return
        if (!current.compareAndSet(device, null)) return
        watch?.cancel()
        pending.clear()
        _stage.value = LinkStage.FAILED
    }

    /** The screen showed the failure. */
    fun failureShown() {
        _stage.compareAndSet(LinkStage.FAILED, LinkStage.IDLE)
    }

    /** A pair that was scanned and never answered, left behind by a process that ended mid-link, is dropped. */
    suspend fun dropStale() {
        if (_stage.value.active) return
        devices.ownDevices().filter { !it.main && it.name.isBlank() }.forEach {
            devices.deleteOwnDevice(it.id)
            transport.retire(it.linkOurDid, it.linkPeerDid)
        }
    }

    /** The linked device [ownDeviceId] told us of the first DID it made: it has filed the snapshot. */
    fun deviceReady(ownDeviceId: String) {
        reported = ownDeviceId
    }

    /** The new device answered [accept] from its link DID [peerDid]: it is named, and its snapshot goes out. */
    suspend fun accepted(peerDid: String, accept: LinkFrames.Accept) {
        val device = devices.ownDeviceByPeerLink(peerDid) ?: return Logger.d(TAG, "A link-accept from a DID that is no pair dropped")
        if (device.id != accept.nonce || device.main || device.name.isNotBlank()) return Logger.d(TAG, "A link-accept that does not match a pending device dropped")
        if (current.get()?.id != device.id) return Logger.d(TAG, "A link-accept for a link that was undone dropped")
        // Ahead of the name, which tells the outbox that the device answered and may be sent what is said in the chats
        outbox.snapshotBegins(device.id)
        // Noted ahead of the name, which puts the device on the screen
        if (accept.closings) devices.noteGivesClosings(device.id)
        // Only a row that is still unnamed is named: a Cancel that ran meanwhile has deleted it, and it stays deleted
        if (!devices.nameOwnDevice(device.id, accept.name.ifBlank { accept.platform }, accept.platform)) return Logger.d(TAG, "A link-accept for a pair that is gone dropped")
        if (current.get()?.id != device.id) return
        _stage.compareAndSet(LinkStage.WAITING, LinkStage.PREPARING)
        // The new device may lower no further than this one, so it is told the level. Queued first: the snapshot's send takes it along
        sync.levelByItself(env.level().name.lowercase(Locale.ROOT))
        // A mark that stays as it was only costs the link when the process ends before the device is on a list
        val queued = snapshots.send(device.id) { if (current.get()?.id == device.id) mark(device, sent = true) }
        if (!queued) {
            Logger.w(TAG, "The snapshot of a new device could not be made")
            current.get()?.let { fail(it) }
            return
        }
        _stage.compareAndSet(LinkStage.PREPARING, LinkStage.SENDING)
    }

    private fun mark(device: OwnDevice, sent: Boolean) = pending.put(PendingLink(LinkKeys.markOf(device.id), joinerAtMaximum, sent))

    private suspend fun isOnTheAccount(device: OwnDevice) = reported == device.id || devices.isListed(device.id)

    private fun finish(device: OwnDevice) {
        if (!current.compareAndSet(device, null)) return
        pending.clear()
        _stage.value = LinkStage.IDLE
    }

    private suspend fun supervise(device: OwnDevice) {
        var quiet = 0L
        var at = _stage.value
        var owed = -1
        while (true) {
            delay(POLL_MS)
            quiet += POLL_MS
            val stage = _stage.value
            if (!stage.active || current.get() !== device) return
            if (stage != at) {
                at = stage
                quiet = 0
            }
            if (stage != LinkStage.WAITING && isOnTheAccount(device)) return finish(device)
            when (stage) {
                LinkStage.WAITING -> if (quiet >= LinkCodec.ACCEPT_SECONDS * 1000) return fail(device)
                LinkStage.SENDING -> {
                    val left = outbox.owedTo(device.id)
                    when {
                        left == 0 -> _stage.compareAndSet(LinkStage.SENDING, LinkStage.SETTLING)
                        left != owed -> {
                            owed = left
                            quiet = 0
                        }
                        quiet >= LinkCodec.SNAPSHOT_STALL_SECONDS * 1000 -> return fail(device)
                    }
                }
                LinkStage.SETTLING -> when {
                    joinerAtMaximum || roots.all().isEmpty() -> return finish(device)
                    quiet >= LinkCodec.READY_SECONDS * 1000 -> return fail(device)
                }
                else -> Unit
            }
        }
    }

    private suspend fun fail(device: OwnDevice) {
        Logger.d(TAG, "A link made no progress and was undone")
        undo(device, LinkStage.FAILED)
    }

    /**
     * Drops the pair of [device] once: its row (and with it the snapshot still queued), its session and its link DID. A device that
     * answered may already hold the snapshot and have sent its keys, so it is withdrawn from the lists and told to leave; an `unlink`
     * that is not taken in time stays owed, as with a removed device, and the pair stays open until it is.
     */
    private suspend fun undo(device: OwnDevice, then: LinkStage) {
        if (!current.compareAndSet(device, null)) return
        val answered = devices.ownDeviceById(device.id)?.name?.isNotBlank() == true
        var told = true
        if (answered) {
            val result = withTimeoutOrNull(UNLINK_SECONDS * 1000) {
                transport.send(SyncWire.TYPE, LinkItems.unlinkBody(), device.linkOurDid, device.linkPeerDid)
            }
            told = result == WireResult.ACKED || result == WireResult.REFUSED
            lists.withdraw(device.id, atOnce = false)
            if (!told) devices.oweUnlink(device)
        }
        devices.deleteOwnDevice(device.id)
        if (told) transport.retire(device.linkOurDid, device.linkPeerDid)
        if (answered) lists.sendWithdrawn()
        if (pending.get()?.isOf(device) == true) pending.clear()
        // A link started meanwhile has its own stage
        if (current.get() == null) _stage.value = then
    }

    /**
     * Tells the device that showed [code] why it is not linked, over a pair of its own that is retired once the frame has gone: the
     * device would otherwise wait for the link until its code lapses. The frame carries the reason and the code's nonce, nothing else.
     * Said once per code, however often the camera reads it.
     */
    private fun tellRefused(code: LinkCode, reason: LinkRefusal) {
        if (reason !in TOLD || toldNonce.getAndSet(code.nonce) == code.nonce) return
        scope.launch {
            val ourDid = transport.mintLinkDid() ?: return@launch
            try {
                withTimeoutOrNull(LinkCodec.ACCEPT_SECONDS * 1000) {
                    if (transport.startSession(ourDid, code.did, code.keys)) {
                        transport.send(LinkFrames.TYPE_REFUSED, LinkFrames.refusedBody(code.nonce, reason), ourDid, code.did)
                    }
                }
            } finally {
                withContext(NonCancellable) { transport.retire(ourDid, code.did) }
            }
        }
    }

    private suspend fun rulesAgainst(code: LinkCode): LinkRefusal? = LinkRules.check(
        code = code,
        accountLevel = env.level(),
        isMain = devices.isMain(),
        subscribed = env.subscribed(),
        linkedPeerDids = devices.ownDevices().filter { !it.main }.map { it.linkPeerDid },
    )

    private companion object {
        const val TAG = "DEVICE_LINK"
        const val POLL_MS = 5_000L
        const val UNLINK_SECONDS = 5L

        /** The refusals a device that showed a code is told of; it cannot act on the other two. */
        val TOLD = setOf(LinkRefusal.NO_SUBSCRIPTION, LinkRefusal.LEVEL_BELOW, LinkRefusal.LIMIT)
    }
}

/** Makes the link snapshot and queues it, chunk by chunk, for the new device alone. */
class SnapshotSender @Inject constructor(
    private val archive: LinkArchive,
    private val outbox: SyncQueue,
) {

    /**
     * False when the archive could not be written or queued. [ownDeviceId] is the link nonce, which keys the archive. [onQueued] runs once all
     * of it is queued and before any of it is sent, which can take long: from there on it leaves in the next process too.
     */
    suspend fun send(ownDeviceId: String, onQueued: () -> Unit): Boolean {
        val out = ByteArrayOutputStream()
        val key = LinkKeys.snapshotKey(ownDeviceId)
        try {
            if (archive.createLink(out, key) !is BackupResult.Success) return false
        } finally {
            key.fill(0)
        }
        val chunks = SnapshotChunker.split(UUID.randomUUID().toString(), out.toByteArray())
        var queued = false
        outbox.queueForPerson(ownDeviceId, chunks.map(LinkItems::snapshot)) {
            queued = true
            onQueued()
        }
        return queued
    }
}
