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
 * account with no chats: those ask for no answer, only that the reports have left.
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

    /** Makes the DIDs and returns once the main device has them. It tries for as long as its caller lets it. */
    suspend fun await() {
        var untilMint = 0L
        while (true) {
            if (untilMint <= 0) untilMint = if (mint() > 0 && atMaximum()) NEXT_MAILBOX_MS else RETRY_MS
            if (isComplete()) return
            if (withTimeoutOrNull(RETRY_MS) { named.first { it } } == true) return
            untilMint -= RETRY_MS
            queue.flush()
        }
    }

    private suspend fun isComplete(): Boolean = guarded(false) {
        when {
            named.value || roots.all().isEmpty() -> true
            roots.all().any { roots.isListed(it.root) } -> false
            devices.thisDeviceRoots().isEmpty() -> false
            else -> devices.ownDevices().filter { it.main }.all { queue.nothingOwedTo(it.id) }
        }
    }

    /** At Maximum one DID, a mailbox, goes out and has its time to be answered before the next: several at once would tie them together. */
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
        const val NEXT_MAILBOX_MS = 5 * 60_000L
    }
}
