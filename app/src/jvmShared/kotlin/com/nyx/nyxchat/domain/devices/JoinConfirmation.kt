package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * The last step of a join: the main device answers the first DID this device made with a signed list that names it, and only then is
 * this device a part of the account. A main device signs no list for a group the account has left, and has nothing to sign for an
 * account with no chats: those ask for no answer, only that the reports have left. At Maximum the report of a new mailbox waits until the
 * link of the pair next comes up by itself, which can be a day (`docs/protocols/mailboxes.md`), so there the join is complete once the first
 * mailbox is made and its report is queued with it.
 */
@Singleton
class JoinConfirmation @Inject constructor(
    private val env: LinkEnvironment,
    private val devices: DeviceBook,
    private val roots: RootChats,
    private val minter: DeviceMinter,
    private val queue: SyncQueue,
) {
    private val named = MutableStateFlow(false)
    private val heard = AtomicInteger()

    fun reset() {
        named.value = false
    }

    /** Lists of the main device came, whether or not they name this device. */
    fun onLists() {
        heard.incrementAndGet()
    }

    /** A list of the main device names the DID of this device under its root. */
    fun onNamed() {
        named.value = true
    }

    /**
     * Makes the DIDs in [passes] and returns true as soon as the join is complete, however many are left: they follow in [passes].
     * False when nothing moved for [LinkCodec.JOIN_CONFIRM_SECONDS]: no DID was made, nothing left this device and no list came. A large
     * account on a slow line may take longer than that as a whole.
     */
    suspend fun await(passes: CoroutineScope): Boolean {
        val complete = MutableStateFlow(false)
        val begun = TimeSource.Monotonic.markNow()
        passes.launch {
            makeDids(begun)
            complete.value = true
            if (!guarded(true) { atMaximum() }) mint(DeviceMinter.MAX_PER_PASS)
        }
        val done = combine(named, complete) { listed, whole -> listed || whole }
        var before = standing(null)
        var quiet = 0L
        while (quiet < LinkCodec.JOIN_CONFIRM_SECONDS * 1000) {
            if (withTimeoutOrNull(LOOK_MS) { done.first { it } } == true) {
                Logger.i(TAG, "Join: confirmed ${begun.elapsedNow().inWholeMilliseconds} ms after the import")
                return true
            }
            val now = standing(before)
            quiet = if (now.isAheadOf(before)) 0 else quiet + LOOK_MS
            before = now
        }
        return false
    }

    /**
     * The first DID goes alone. The main device takes what this one sends in turn, so with the reports of the other chats on the way too the ask
     * for the history, which follows the first list, would wait behind them. They do not wait longer than one round for that list.
     */
    private suspend fun makeDids(begun: TimeMark) {
        var limit = 1
        while (true) {
            if (mint(limit) > 0) Logger.i(TAG, "Join: a chat ready and reported ${begun.elapsedNow().inWholeMilliseconds} ms after the import")
            if (isComplete()) return
            if (withTimeoutOrNull(RETRY_MS) { named.first { it } } == true) return
            queue.flush()
            limit = DeviceMinter.MAX_PER_PASS
        }
    }

    /** How far the last stage got: the DIDs [made], the items still [owed] to the main device and how often it was [heard]. */
    private class Standing(val made: Int, val owed: Int, val heard: Int) {
        fun isAheadOf(before: Standing) = made > before.made || owed < before.owed || heard > before.heard
    }

    private suspend fun standing(before: Standing?): Standing = guarded(before ?: Standing(0, 0, 0)) {
        Standing(devices.thisDeviceRoots().size, devices.ownDevices().filter { it.main }.sumOf { queue.owedTo(it.id) }, heard.get())
    }

    private suspend fun isComplete(): Boolean = guarded(false) {
        when {
            named.value || roots.all().isEmpty() -> true
            devices.thisDeviceRoots().isEmpty() -> false
            atMaximum() -> true
            roots.all().any { roots.isListed(it.root) } -> false
            else -> devices.ownDevices().filter { it.main }.all { queue.nothingOwedTo(it.id) }
        }
    }

    /**
     * [isComplete] for a device that a process before this one filed the account on. The mark of a join can outlast it: the process ends between
     * the list and the mark.
     */
    suspend fun wasComplete(): Boolean = devices.isThisDeviceListed() || roots.all().isEmpty() || atMaximum() && devices.thisDeviceRoots().isNotEmpty()

    /** At Maximum one, a mailbox: several at once would tie them together, and the rest follow on the schedule of the chat moves. */
    private suspend fun mint(limit: Int): Int = guarded(0) { minter.mintAll(if (atMaximum()) DeviceMinter.CHATS_AT_MAXIMUM else limit) }

    private suspend fun atMaximum() = env.level() == PrivacyLevel.MAXIMUM

    private suspend fun <T> guarded(otherwise: T, step: suspend () -> T): T = try {
        step()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(TAG, "A step of the last stage of a join failed: ${e.javaClass.simpleName}")
        otherwise
    }

    private companion object {
        const val TAG = "DEVICE_LINK"
        const val RETRY_MS = 15_000L
        const val LOOK_MS = 5_000L
    }
}
