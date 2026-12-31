package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.backup.BackupResult
import com.nyx.nyxchat.domain.backup.BackupWorkHold
import com.nyx.nyxchat.domain.backup.LinkArchive
import com.nyx.nyxchat.domain.control.WireResult
import com.nyx.nyxchat.domain.model.PeerBundle
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.utils.isStoreFailure
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton

/** How far this new device has got in joining an account; the "Waiting for your main device" screen reads it. */
enum class JoinStep {
    IDLE,

    /** The code is on the screen, waiting for the main device to scan it. */
    SHOWING_CODE,

    /** The main device scanned the code and the pair is made; the snapshot is on its way. */
    PAIRED,

    /** The snapshot is arriving. */
    RECEIVING,

    /** The snapshot is being filed. */
    IMPORTING,

    /** The device is making its own DID for each chat. */
    MINTING,

    DONE,

    /** The snapshot did not arrive intact or could not be filed; the join starts over from the code. */
    FAILED,

    /** The main device read the code and will not link this device; [JoinProgress.refusal] says why. */
    REFUSED,
    ;

    /** A join is under way, the code on show included: the device must not lock or close its session until it ends. */
    val underway: Boolean get() = this != IDLE && this != FAILED && this != DONE && this != REFUSED
}

/**
 * Where the join is. From the moment the main device has paired until the join ends it also holds [BackupWorkHold], so the
 * close of the session after an app lock waits for the snapshot. A step that does not follow in time (the main device cancelled
 * or gave up, or the snapshot stopped) ends the join as [JoinStep.FAILED]; every [set] of a step restarts that clock, so a
 * snapshot that keeps arriving is not cut off.
 */
@Singleton
class JoinProgress @Inject constructor(
    private val workHold: BackupWorkHold,
    @ApplicationScope private val scope: CoroutineScope,
) {
    private val _step = MutableStateFlow(JoinStep.IDLE)
    val step: StateFlow<JoinStep> = _step.asStateFlow()

    private val _refusal = MutableStateFlow<LinkRefusal?>(null)

    /** Why the main device refused the link, while the step is [JoinStep.REFUSED]. */
    val refusal: StateFlow<LinkRefusal?> = _refusal.asStateFlow()

    private var holding = false
    private var watchdog: Job? = null
    private var generation = 0

    @Synchronized
    fun refuse(reason: LinkRefusal) {
        if (set(JoinStep.REFUSED)) _refusal.value = reason
    }

    /** True when [step] was taken. A join that has ended stays as it ended until it is cancelled or a new code is shown, so a late step cannot undo its end. */
    @Synchronized
    fun set(step: JoinStep): Boolean {
        val now = _step.value
        if ((now == JoinStep.FAILED || now == JoinStep.DONE || now == JoinStep.REFUSED) && step != JoinStep.IDLE && step != JoinStep.SHOWING_CODE) return false
        val hold = step.underway && step != JoinStep.SHOWING_CODE
        if (hold && !holding) workHold.acquire()
        if (!hold && holding) workHold.release()
        holding = hold
        if (step != JoinStep.REFUSED) _refusal.value = null
        _step.value = step
        watchdog?.cancel()
        val armed = ++generation
        // The import is bounded by its own timeout, so no watchdog runs over it
        watchdog = if (step == JoinStep.PAIRED || step == JoinStep.RECEIVING) {
            scope.launch {
                delay(LinkCodec.JOIN_STALL_SECONDS * 1000)
                failIf(armed)
            }
        } else {
            null
        }
        return true
    }

    @Synchronized
    private fun failIf(armed: Int) {
        if (generation == armed) set(JoinStep.FAILED)
    }
}

/**
 * Joins this install to another device's account as a linked device (protocol 7.6 and 7.7): the code it shows, the pair
 * the main device makes with it, the snapshot it files, the lists and spares it takes and the DIDs it mints.
 *
 * The device never holds a root key. What the main device sends is filed by the same importer a backup uses, under its own
 * mediator account and privacy level.
 */
@Singleton
class JoinAccountUseCase @Inject constructor(
    private val env: LinkEnvironment,
    private val transport: LinkTransport,
    private val devices: DeviceBook,
    private val archive: LinkArchive,
    private val minter: DeviceMinter,
    private val signer: ListSigner,
    private val spares: SpareSessions,
    private val progress: JoinProgress,
    private val rootMover: LinkedRootMover,
    private val history: HistoryArrival,
) {

    /** When the code on show was made. Null after a restart: a code the screen no longer shows has lapsed. */
    @Volatile internal var codeShownAt: Long? = null

    internal var clock: () -> Long = System::currentTimeMillis

    private val assembler = SnapshotAssembler({ File(env.cacheDirectory(), SNAPSHOT_FILE) })

    /** The code to show, or null when a link DID could not be made. */
    suspend fun showCode(): String? {
        cancel()
        val did = transport.mintLinkDid() ?: return null
        val bundle = transport.mintLinkBundle(did) ?: return null
        val nonce = ByteArray(NONCE_BYTES).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
        // The row says: a pair is waiting on this DID, and the other end is the main device. The main device's DID fills it in
        devices.putOwnDevice(OwnDevice(id = nonce, name = "", platform = "", main = true, linkOurDid = did, linkPeerDid = ""))
        codeShownAt = clock()
        progress.set(JoinStep.SHOWING_CODE)
        return LinkCodec.encode(LinkCode(did, nonce, env.level(), env.platform(), bundle.inviteKeys()))
    }

    /** Gives up the join: nothing of the code is left to answer. */
    suspend fun cancel() {
        assembler.reset()
        codeShownAt = null
        devices.ownDevices().filter { it.main }.forEach {
            devices.deleteOwnDevice(it.id)
            transport.retire(it.linkOurDid, it.linkPeerDid)
        }
        progress.set(JoinStep.IDLE)
    }

    /**
     * An `unlink` came before the join was done: the main device undid the link, so the join starts over from the code, with the
     * PIN already chosen, and the account is not deleted. False when the join was done or never ran here, and the unlink is a real one.
     */
    fun resetBeforeDone(): Boolean {
        val step = progress.step.value
        if (step != JoinStep.PAIRED && step != JoinStep.RECEIVING && step != JoinStep.FAILED) return false
        assembler.reset()
        progress.set(JoinStep.FAILED)
        return true
    }

    /** The main device's `link` reached our link DID [ourDid] from its [from]: the pair is made, and it is answered. */
    suspend fun onLink(ourDid: String, from: String, link: LinkFrames.Link) {
        val pending = devices.pendingJoinOn(ourDid) ?: return Logger.d(TAG, "A link frame with no code waiting dropped")
        if (pending.id != link.nonce) return Logger.d(TAG, "A link frame with the wrong nonce dropped")
        // The code is good for LinkCodec.VALIDITY_SECONDS: after that nobody who saw it can claim the join
        val shown = codeShownAt
        if (shown == null || clock() - shown > LinkCodec.VALIDITY_SECONDS * 1000) {
            cancel()
            return Logger.d(TAG, "A link frame for a lapsed code dropped")
        }
        devices.putOwnDevice(pending.copy(linkPeerDid = from, name = link.name))
        progress.set(JoinStep.PAIRED)
        val sent = transport.send(LinkFrames.TYPE_ACCEPT, LinkFrames.acceptBody(link.nonce, env.deviceName(), env.platform()), ourDid, from)
        if (sent == WireResult.REFUSED) Logger.w(TAG, "The link-accept was refused")
    }

    /** The main device read the code we show and refused to link us, on our link DID [ourDid]: the code is spent and the screen says why. */
    suspend fun onRefused(ourDid: String, refused: LinkFrames.Refused) {
        val pending = devices.pendingJoinOn(ourDid) ?: return Logger.d(TAG, "A link-refused with no code waiting dropped")
        if (pending.id != refused.nonce) return Logger.d(TAG, "A link-refused with the wrong nonce dropped")
        assembler.reset()
        codeShownAt = null
        devices.deleteOwnDevice(pending.id)
        transport.retire(pending.linkOurDid, pending.linkPeerDid)
        progress.refuse(refused.reason)
    }

    /** A chunk of the snapshot came from the main device. */
    suspend fun onSnapshot(chunk: SnapshotChunk) {
        if (progress.step.value == JoinStep.FAILED) return Logger.d(TAG, "A snapshot chunk after a failed join dropped")
        val main = devices.ownDevices().firstOrNull { it.main && it.linkPeerDid.isNotEmpty() } ?: return Logger.d(TAG, "A snapshot with no pair dropped")
        when (val step = assembler.take(chunk)) {
            SnapshotStep.Ignored -> Unit
            SnapshotStep.Progress -> progress.set(JoinStep.RECEIVING)
            is SnapshotStep.Complete -> import(step.file, main)
        }
    }

    private suspend fun import(file: File, main: OwnDevice) {
        progress.set(JoinStep.IMPORTING)
        val key = LinkKeys.snapshotKey(main.id)
        // The same limit as the watchdog: an import that has been failed must not go on filing, and must not report DONE after
        val result = try {
            withTimeoutOrNull(LinkCodec.JOIN_IMPORT_SECONDS * 1000) { file.inputStream().use { archive.restoreLink(it, key) } }
        } finally {
            key.fill(0)
            file.delete()
        }
        if (result !is BackupResult.Success) {
            progress.set(JoinStep.FAILED)
            return
        }
        if (!progress.set(JoinStep.MINTING)) return
        mintNew()
        history.owe()
        progress.set(JoinStep.DONE)
    }

    /** Mints the DIDs of the roots this linked device has none under yet; the main device has nothing to mint. */
    suspend fun mintNew() {
        if (devices.isMain()) return
        try {
            // At Maximum each DID is a mailbox: the most recent chat gets its own now, so the device is not mute in it, and the rest one at a time
            // on the schedule of the chat moves ([com.nyx.nyxchat.data.repository.DidRebindScheduler])
            minter.mintAll(if (env.level() == PrivacyLevel.MAXIMUM) DeviceMinter.CHATS_AT_MAXIMUM else DeviceMinter.MAX_PER_PASS)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "Minting the device DIDs failed: ${e.javaClass.simpleName}")
        }
    }

    /**
     * The main device's `lists`: the signed lists of our roots, to carry in band, and the spares to start sessions from. A list
     * that names a DID of this device under another root is that root's move to a new DID: the device follows it.
     */
    suspend fun onLists(lists: OwnLists) {
        for (entry in lists.lists) {
            val version = ListVersions.of(entry.blob) ?: continue
            val named = ListBlob.devicesOf(entry.blob)
            devices.thisDeviceRoots().firstOrNull { it != entry.root && devices.thisDeviceDid(it) in named }?.let { rootMover.move(it, entry.root) }
            devices.putOwnList(entry.root, version, signer.tag(entry.blob), entry.blob)
        }
        for (spare in lists.spares) {
            val ours = devices.thisDeviceDid(spare.root) ?: continue
            try {
                spares.start(ours, spare.peer, PeerBundle(spare.ik, spare.otk, spare.kem, spare.caps))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e.isStoreFailure()) throw e
                Logger.w(TAG, "A spare could not start a session: ${e.javaClass.simpleName}")
            }
        }
    }

    private companion object {
        const val TAG = "DEVICE_LINK"
        const val NONCE_BYTES = 16
        const val SNAPSHOT_FILE = "link-snapshot.part"
    }
}
