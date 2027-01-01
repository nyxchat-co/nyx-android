package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.backup.BackupFailure
import com.nyx.nyxchat.domain.backup.BackupResult
import com.nyx.nyxchat.domain.backup.BackupWorkHold
import com.nyx.nyxchat.domain.backup.LinkArchive
import com.nyx.nyxchat.domain.control.WireResult
import com.nyx.nyxchat.domain.model.PeerBundle
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.utils.isStoreFailure
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicReference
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

    /** A join that did not finish is being undone, in this process or after the end of the one it ran in; the next starts from nothing. */
    STARTING_OVER,
    ;

    /** A join is under way, the code on show included: the device must not lock or close its session until it ends. */
    val underway: Boolean get() = this != IDLE && this != FAILED && this != DONE && this != REFUSED

    /** The main device has this device's code and the account is on its way in. */
    val arriving: Boolean get() = this == PAIRED || this == RECEIVING || this == IMPORTING || this == MINTING
}

/** What stopped a join and would stop the next one too, until the person does something about it on this device. */
enum class JoinProblem {
    /** The main device runs a newer Nyx, whose account this version cannot file. */
    OUTDATED,

    /** This device has no room for the account. */
    NO_SPACE,
}

/**
 * Where the join is. From the moment the main device has paired until the join ends it also holds [BackupWorkHold], so the
 * close of the session after an app lock waits for the snapshot. A step that does not follow in time (the main device cancelled
 * or gave up, or the snapshot stopped) ends the join as [JoinStep.FAILED]; every [set] of a step restarts that clock, so a
 * snapshot that keeps arriving is not cut off. The hours a computer slept count: the main device has given up long since.
 */
@Singleton
class JoinProgress @Inject constructor(
    private val workHold: BackupWorkHold,
    private val clock: LinkClock,
    marker: JoinMarker,
    @ApplicationScope private val scope: CoroutineScope,
) {
    // A join the last process did not finish: until it is undone what is here is not an account's to tell the main device of
    private val _step = MutableStateFlow(if (marker.stage() in UNDONE_AT_START) JoinStep.STARTING_OVER else JoinStep.IDLE)
    val step: StateFlow<JoinStep> = _step.asStateFlow()

    private val _refusal = MutableStateFlow<LinkRefusal?>(null)

    /** Why the main device refused the link, while the step is [JoinStep.REFUSED]. */
    val refusal: StateFlow<LinkRefusal?> = _refusal.asStateFlow()

    private val _problem = MutableStateFlow<JoinProblem?>(null)

    /** What the person has to put right before another code, while the step is [JoinStep.FAILED]. */
    val problem: StateFlow<JoinProblem?> = _problem.asStateFlow()

    private var holding = false
    private var watchdog: Job? = null
    private var since = 0L

    /** When the step last changed: [since] is counted anew at every chunk of the snapshot. */
    private var entered = clock.elapsedMs()

    @Synchronized
    fun refuse(reason: LinkRefusal) {
        if (set(JoinStep.REFUSED)) _refusal.value = reason
    }

    @Synchronized
    fun fail(problem: JoinProblem?) {
        if (_step.value in ENDED) return
        _problem.value = problem
        set(JoinStep.FAILED)
    }

    /** The join that was being undone turned out to be complete, or to be none of this install's. */
    @Synchronized
    fun settle() {
        set(JoinStep.IDLE)
        set(JoinStep.DONE)
    }

    /** True when [step] was taken. A join that has ended stays as it ended until it is cancelled or a new code is shown, so a late step cannot undo its end. */
    @Synchronized
    fun set(step: JoinStep): Boolean {
        val now = _step.value
        if (now in ENDED && step !in AFTER_AN_END) return false
        val hold = step.arriving || step == JoinStep.STARTING_OVER
        if (hold && !holding) workHold.acquire()
        if (!hold && holding) workHold.release()
        holding = hold
        if (step != JoinStep.REFUSED) _refusal.value = null
        if (step != JoinStep.FAILED) _problem.value = null
        _step.value = step
        since = clock.elapsedMs()
        if (step != now) {
            Logger.i(TAG, "Join: $step after ${since - entered} ms of $now")
            entered = since
        }
        watchdog?.cancel()
        // The import and what follows it are bounded by their own timeouts, so no watchdog runs over them
        watchdog = if (step in WAITING) scope.launch { watch() } else null
        return true
    }

    private suspend fun watch() {
        do {
            delay(WATCH_MS)
        } while (!failIfStalled())
    }

    /** Fails a join whose main device has been quiet for too long. True when the step no longer waits for it. */
    @Synchronized
    fun failIfStalled(): Boolean {
        if (_step.value in WAITING && clock.elapsedMs() - since >= LinkCodec.JOIN_STALL_SECONDS * 1000) set(JoinStep.FAILED)
        return _step.value !in WAITING
    }

    private companion object {
        const val TAG = "DEVICE_LINK"
        const val WATCH_MS = 5_000L

        val WAITING = setOf(JoinStep.PAIRED, JoinStep.RECEIVING)
        val ENDED = setOf(JoinStep.FAILED, JoinStep.DONE, JoinStep.REFUSED, JoinStep.STARTING_OVER)
        val AFTER_AN_END = setOf(JoinStep.IDLE, JoinStep.SHOWING_CODE, JoinStep.STARTING_OVER)
        val UNDONE_AT_START = setOf(JoinStage.PAIRED, JoinStage.FILED)
    }
}

/**
 * Joins this install to another device's account as a linked device (protocol 7.6 and 7.7): the code it shows, the pair
 * the main device makes with it, the snapshot it files, the lists and spares it takes and the DIDs it mints.
 *
 * The device never holds a root key. What the main device sends is filed by the same importer a backup uses, under its own
 * mediator account and privacy level.
 *
 * A join ends whole or not at all. It is complete when the main device has this device on its lists ([JoinConfirmation]), and only
 * then does the mark of a pending join go ([JoinMarker]). Whatever ends it before that starts it over: from a new code while nothing
 * was filed, with the PIN kept, and otherwise from Welcome, after this install erased itself ([UnfinishedJoin]).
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
    private val marker: JoinMarker,
    private val confirmation: JoinConfirmation,
    private val unfinished: UnfinishedJoin,
    private val clock: LinkClock,
    workHold: BackupWorkHold,
    @ApplicationScope private val scope: CoroutineScope,
) {

    /** When the code on show was made. Null after a restart: a code the screen no longer shows has lapsed. */
    @Volatile private var codeShownAt: Long? = null

    /** The import and what follows it. It outlives the frame that brought the last chunk. */
    @Volatile private var filing: Job? = null

    private val undoing = AtomicReference<Job?>(null)

    /**
     * A code is made, claimed or given up, and the last chunk taken as far as the mark that the account is being filed, by one caller at a
     * time: each decides by the mark and the pair, and none may act on what another is about to change.
     */
    private val turn = Mutex()

    init {
        workHold.onStop { filing?.cancelAndJoin() }
    }

    private val assembler = SnapshotAssembler({ File(env.cacheDirectory(), SNAPSHOT_FILE) })

    /** How long the code has been on show, or null when there is none. */
    fun codeAgeMs(): Long? = codeShownAt?.let { clock.elapsedMs() - it }

    /** The code to show, or null when a link DID could not be made or a join that filed the account has to be undone first. */
    suspend fun showCode(): String? = turn.withLock { newCode() }

    /**
     * After a login: whether a join is still to be finished or undone here. A mark whose join is complete, or that is none of this install's,
     * goes instead: it must neither keep an account from its chats nor have it erased.
     */
    suspend fun isPending(): Boolean = turn.withLock {
        val stage = marker.stage() ?: return@withLock false
        val underWay = progress.step.value.arriving ||
            try {
                unfinished.isUnderWay(stage)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Whether a join is under way could not be read: ${e.javaClass.simpleName}")
                true
            }
        if (underWay) return@withLock true
        if (!marker.finish()) Logger.w(TAG, "The mark of a join that is over is still there")
        progress.settle()
        false
    }

    /**
     * Whether the snapshot of the account is still to come. It is filed only where there is no chat, and it holds every chat the main device
     * had when it was made.
     */
    fun awaitsSnapshot(): Boolean = marker.stage().let { it == JoinStage.CODE || it == JoinStage.PAIRED }

    private suspend fun newCode(): String? {
        if (isLinked()) return null
        if (marker.stage() == JoinStage.FILED) {
            startOver()
            return null
        }
        drop()
        scope.launch { tellLeft() }
        if (!marker.mark(JoinStage.CODE)) return null
        confirmation.reset()
        val did = transport.mintLinkDid() ?: return null
        val bundle = transport.mintLinkBundle(did) ?: return null
        val nonce = ByteArray(NONCE_BYTES).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
        // The row says: a pair is waiting on this DID, and the other end is the main device. The main device's DID fills it in
        devices.putOwnDevice(OwnDevice(id = nonce, name = "", platform = "", main = true, linkOurDid = did, linkPeerDid = ""))
        codeShownAt = clock.elapsedMs()
        progress.set(JoinStep.SHOWING_CODE)
        return LinkCodec.encode(LinkCode(did, nonce, env.level(), env.platform(), bundle.inviteKeys()))
    }

    /** Gives up the join: nothing of the code is left to answer. */
    suspend fun cancel() = turn.withLock {
        if (isLinked()) return@withLock
        if (marker.stage() == JoinStage.FILED) return@withLock startOver()
        drop()
        // The keys of the pair go with the session the caller closes now
        withTimeoutOrNull(TELL_MS) { tellLeft() }
        if (marker.stage() == JoinStage.FILED) return@withLock startOver()
        if (!marker.clear()) Logger.w(TAG, "The mark of a pending join is still there")
    }

    /** Whether a join is complete here: its pair is the account's, and neither a code nor a cancel may touch it. */
    private suspend fun isLinked() = marker.stage() == null && devices.ownDevices().any { it.main && it.linkPeerDid.isNotEmpty() }

    private suspend fun drop() {
        assembler.reset()
        codeShownAt = null
        unfinished.dropPair()
        progress.set(JoinStep.IDLE)
    }

    private suspend fun tellLeft() {
        try {
            unfinished.tellLeft()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "The main device was not told of a join that ended: ${e.javaClass.simpleName}")
        }
    }

    /** Undoes a join that filed the account, once: this install erases itself and starts again. */
    private fun startOver(tell: Boolean = true, problem: JoinProblem? = null) {
        progress.set(JoinStep.STARTING_OVER)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            filing?.cancelAndJoin()
            if (!unfinished.erase(tell, problem)) {
                undoing.set(null)
                progress.settle()
            }
        }
        if (undoing.compareAndSet(null, job)) job.start() else job.cancel()
    }

    /**
     * An `unlink` came before the join was done: the main device undid the link, so the join starts over and no account is deleted.
     * False when the join was done or never ran here, and the unlink is a real one.
     */
    fun resetBeforeDone(): Boolean {
        when (marker.stage()) {
            null -> return false
            JoinStage.FILED -> startOver(tell = false)
            JoinStage.CODE, JoinStage.PAIRED -> {
                assembler.reset()
                progress.set(JoinStep.FAILED)
            }
        }
        return true
    }

    /** The main device's `link` reached our link DID [ourDid] from its [from]: the pair is made, and it is answered. */
    suspend fun onLink(ourDid: String, from: String, link: LinkFrames.Link) {
        if (!turn.withLock { claim(ourDid, from, link) }) return
        val sent = transport.send(LinkFrames.TYPE_ACCEPT, LinkFrames.acceptBody(link.nonce, env.deviceName(), env.platform()), ourDid, from)
        if (sent == WireResult.REFUSED) Logger.w(TAG, "The link-accept was refused")
    }

    private suspend fun claim(ourDid: String, from: String, link: LinkFrames.Link): Boolean {
        val pending = devices.pendingJoinOn(ourDid)
        if (pending == null || pending.id != link.nonce) {
            Logger.d(TAG, "A link frame for no code of this device dropped")
            return false
        }
        // The code is good for LinkCodec.VALIDITY_SECONDS: after that nobody who saw it can claim the join
        val age = codeAgeMs()
        if (age == null || age > LinkCodec.VALIDITY_SECONDS * 1000) {
            drop()
            Logger.d(TAG, "A link frame for a lapsed code dropped")
            return false
        }
        if (!marker.mark(JoinStage.PAIRED)) {
            Logger.w(TAG, "The mark of a pending join could not be written")
            drop()
            return false
        }
        devices.putOwnDevice(pending.copy(linkPeerDid = from, name = link.name))
        progress.set(JoinStep.PAIRED)
        return true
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

    /** A chunk of the snapshot came from the main device. With the last one this returns once the account is filed: the items behind it belong to its rows. */
    suspend fun onSnapshot(chunk: SnapshotChunk) {
        turn.withLock { take(chunk) }?.await()
    }

    private suspend fun take(chunk: SnapshotChunk): Deferred<Unit>? {
        progress.failIfStalled()
        val now = progress.step.value
        val main = devices.ownDevices().firstOrNull { it.main && it.linkPeerDid.isNotEmpty() }
        if (now != JoinStep.PAIRED && now != JoinStep.RECEIVING || main == null) {
            Logger.d(TAG, "A snapshot chunk no join waits for dropped")
            return null
        }
        when (val step = assembler.take(chunk)) {
            SnapshotStep.Ignored -> Unit
            SnapshotStep.Progress -> progress.set(JoinStep.RECEIVING)
            SnapshotStep.NoSpace -> progress.fail(JoinProblem.NO_SPACE)
            is SnapshotStep.Complete -> return file(step.file, main)
        }
        return null
    }

    /** Files the snapshot in a job of its own, since what follows needs the items behind it. The answer comes once it is filed; null when it is not to be. */
    private fun file(file: File, main: OwnDevice): Deferred<Unit>? {
        if (!progress.set(JoinStep.IMPORTING)) {
            file.delete()
            return null
        }
        if (!marker.mark(JoinStage.FILED)) {
            file.delete()
            progress.fail(JoinProblem.NO_SPACE)
            return null
        }
        val filed = CompletableDeferred<Unit>()
        filing = scope.launch {
            try {
                val imported = try {
                    import(file, main)
                } finally {
                    filed.complete(Unit)
                }
                if (imported) confirm()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "The join could not be finished: ${e.javaClass.simpleName}")
                startOver()
            }
        }
        return filed
    }

    /** False when nothing of the snapshot is here. The join has then failed, or is being undone where something may be left. */
    private suspend fun import(file: File, main: OwnDevice): Boolean {
        val key = LinkKeys.snapshotKey(main.id)
        // The same limit as the watchdog: an import that has been failed must not go on filing, and must not report DONE after
        val result = try {
            withTimeoutOrNull(LinkCodec.JOIN_IMPORT_SECONDS * 1000) { file.inputStream().use { archive.restoreLink(it, key) } }
        } finally {
            key.fill(0)
            file.delete()
        }
        if (result is BackupResult.Success) return true
        val problem = when ((result as? BackupResult.Failed)?.failure) {
            BackupFailure.NewerSchema -> JoinProblem.OUTDATED
            BackupFailure.NoSpace -> JoinProblem.NO_SPACE
            else -> null
        }
        if (unfinished.isUntouched() && marker.mark(JoinStage.PAIRED)) progress.fail(problem) else startOver(problem = problem)
        return false
    }

    /**
     * The join is complete once the main device has this device on its lists and the mark is off the disk. The DIDs that are not made by then
     * follow while the app is open already.
     */
    private suspend fun confirm() = coroutineScope {
        if (!progress.set(JoinStep.MINTING)) return@coroutineScope
        val complete = confirmation.await(this) &&
            withTimeoutOrNull(LinkCodec.JOIN_CONFIRM_SECONDS * 1000) {
                while (!marker.finish()) delay(MARK_RETRY_MS)
                true
            } == true
        if (complete) progress.set(JoinStep.DONE) else startOver()
    }

    /**
     * Mints the DIDs of the roots this linked device has none under yet; the main device has nothing to mint. At Maximum nothing is minted
     * here: a mailbox made as a chat arrives over the link pair would tie that chat to the account for the mediator, so it waits for the
     * schedule ([com.nyx.nyxchat.data.repository.DidRebindScheduler]).
     */
    suspend fun mintNew() {
        if (devices.isMain()) return
        try {
            if (env.level() == PrivacyLevel.MAXIMUM) return
            minter.mintAll()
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
        confirmation.onLists()
        for (entry in lists.lists) {
            val version = ListVersions.of(entry.blob) ?: continue
            val named = ListBlob.devicesOf(entry.blob)
            devices.thisDeviceRoots().firstOrNull { it != entry.root && devices.thisDeviceDid(it) in named }?.let { rootMover.move(it, entry.root) }
            // A chat that moved on without this device's DID takes nothing from it any more: it is not set up here again until asked for
            devices.forgetDroppedDid(entry.root, version, entry.blob)?.let { discard(it) }
            devices.putOwnList(entry.root, version, signer.tag(entry.blob), entry.blob)
            if (devices.thisDeviceDid(entry.root) in named) confirmation.onNamed()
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

    private suspend fun discard(did: String) {
        try {
            transport.discardDeviceDid(did)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e.isStoreFailure()) throw e
            Logger.w(TAG, "A dropped DID was not closed: ${e.javaClass.simpleName}")
        }
    }

    private companion object {
        const val TAG = "DEVICE_LINK"
        const val NONCE_BYTES = 16
        const val SNAPSHOT_FILE = "link-snapshot.part"
        const val TELL_MS = 5_000L
        const val MARK_RETRY_MS = 5_000L
    }
}
