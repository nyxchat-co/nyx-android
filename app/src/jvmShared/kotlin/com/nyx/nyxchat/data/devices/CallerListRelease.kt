package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.local.database.dao.MessageControlOutboxDao
import com.nyx.nyxchat.data.local.database.entity.ControlOutboxKind
import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.call.model.CallSignal
import com.nyx.nyxchat.domain.repository.ControlOutboxRepository
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * A live call shows that the caller's device is reachable now, so the device list its chat is still owed goes to it at once and not
 * behind the next frame. Only on the main device and below Maximum.
 */
@Singleton
class CallerListRelease @Inject constructor(
    private val devices: dagger.Lazy<DeviceDirectory>,
    private val mode: dagger.Lazy<MaxAnonymityMode>,
    private val queued: dagger.Lazy<MessageControlOutboxDao>,
    private val outbox: dagger.Lazy<ControlOutboxRepository>,
    @ApplicationScope private val scope: CoroutineScope,
) {

    /** [signal] came from the device DID [caller] in [conversationId], [ageMs] old. Off the call lane: the send does not hold back the ring. */
    fun heard(conversationId: String, caller: String, signal: CallSignal, ageMs: Long) {
        if (signal !is CallSignal.Offer || ageMs >= LIVE_MS) return
        scope.launch {
            try {
                if (!devices.get().isMain() || mode.get().isOn()) return@launch
                // Only a row that is there: a release with none would send the next one by itself
                if (queued.get().queuedAt(ControlOutboxKind.DEVICES.name, conversationId, "", "", caller) == null) return@launch
                outbox.get().releaseDevices(conversationId, caller)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "The caller's device list was not released (${e.javaClass.simpleName})")
            }
        }
    }

    private companion object {
        const val TAG = "CallerListRelease"

        /** The age below which an offer is live, not one replayed from the mediator's queue. */
        const val LIVE_MS = 10_000L
    }
}
