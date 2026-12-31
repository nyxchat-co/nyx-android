package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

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

    fun reset() {
        named.value = false
    }

    /** A list of the main device names the DID of this device under its root. */
    fun onNamed() {
        named.value = true
    }

    /** Makes the DIDs and returns once the join is complete. It tries for as long as its caller lets it. */
    suspend fun await() {
        while (true) {
            mint()
            if (isComplete()) return
            if (withTimeoutOrNull(RETRY_MS) { named.first { it } } == true) return
            queue.flush()
        }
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

    /** At Maximum one, a mailbox: several at once would tie them together, and the rest follow on the schedule of the chat moves. */
    private suspend fun mint(): Int = guarded(0) { minter.mintAll(if (atMaximum()) DeviceMinter.CHATS_AT_MAXIMUM else DeviceMinter.MAX_PER_PASS) }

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
    }
}
