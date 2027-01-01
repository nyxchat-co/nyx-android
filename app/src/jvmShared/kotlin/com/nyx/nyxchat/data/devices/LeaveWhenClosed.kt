package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.domain.account.DeleteAccountUseCase
import com.nyx.nyxchat.domain.devices.ClosedRefusal
import com.nyx.nyxchat.domain.devices.Closer
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Wipes a linked device that was removed while it was away. Only the main device of the account was ever given the closing of a
 * DID of ours, so one that verifies for the very DID this device has just authenticated as says that it was removed. Anything
 * else is an ordinary failed AUTH. The accounts are closed already, so nothing is asked of the mediator.
 */
@Singleton
class LeaveWhenClosed @Inject constructor(
    private val closer: Closer,
    private val delete: dagger.Lazy<DeleteAccountUseCase>,
) : ClosedRefusal {

    /** One wipe, however many links are refused meanwhile. */
    private val leaving = AtomicBoolean(false)

    override suspend fun take(did: String, closing: ByteArray) {
        val ours = try {
            closer.owner(closing) == did
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Navia closed under a lock: the next refusal is read again
            Logger.d(TAG, "A closing was not read: ${e.javaClass.simpleName}")
            false
        }
        if (!ours || !leaving.compareAndSet(false, true)) return
        try {
            delete.get().eraseOnly(notice = null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The next refusal tries again
            leaving.set(false)
            Logger.w(TAG, "A removed device was not erased: ${e.javaClass.simpleName}")
        }
    }

    private companion object {
        const val TAG = "DEVICE_LINK"
    }
}
