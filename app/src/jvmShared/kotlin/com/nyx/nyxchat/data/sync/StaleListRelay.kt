package com.nyx.nyxchat.data.sync

import com.nyx.nyxchat.data.devices.DeviceDirectory
import com.nyx.nyxchat.data.devices.DeviceListBlob
import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.data.local.database.dao.MessageControlOutboxDao
import com.nyx.nyxchat.data.local.database.entity.ControlOutboxKind
import com.nyx.nyxchat.data.local.database.entity.MessageControlOutboxEntity
import com.nyx.nyxchat.domain.auth.AppLockCleanup
import com.nyx.nyxchat.domain.control.ControlFrameSender
import com.nyx.nyxchat.domain.devices.DeviceFrames
import com.nyx.nyxchat.domain.devices.DevicesFrame
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.model.InboundChannel
import com.nyx.nyxchat.domain.model.InboundReceivedAt
import com.nyx.nyxchat.domain.repository.ControlOutboxRepository
import com.nyx.nyxchat.domain.storage.StorageClock
import com.nyx.nyxchat.domain.sync.StaleListHandler
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import org.json.JSONException
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * Heals a sender whose view of our devices is stale (protocol 5.4). Every inner message carries `dl`,
 * the tag of the list of our devices the sender used. The main device always receives; when that tag is
 * not the tag of the list it holds, it relays the message to our linked devices as a `recv` item
 * (they deduplicate it with the copy the sender did send them) and owes the sender the list as a quiet
 * `devices` row, which rides behind the sender's next frame. A linked device relays nothing, and an
 * account that has no list has no one to relay to.
 *
 * A message the mediator received within the last [LIVE_MS] by our clock shows that its sender is connected: the
 * row leaves right behind it, and wakes nobody. One with no time, or an older one, leaves the row quiet.
 *
 * A `gcall-start` with a stale tag is not relayed, but its sender may seat a removed device in the call it
 * started: the row it is owed leaves at once. At Maximum it waits as every other quiet row does, since a
 * frame to one chat alone there would tell the mediator which pair the start came over. A removed last
 * device leaves no linked one, so this asks for the list alone.
 */
@Singleton
class StaleListRelay @Inject constructor(
    private val directory: DeviceDirectory,
    private val dao: DeviceDao,
    private val outbox: SyncOutbox,
    private val sender: ControlFrameSender,
    private val control: MessageControlOutboxDao,
    private val clock: StorageClock,
    private val routes: SyncRoutes,
    private val outboxFlush: dagger.Lazy<ControlOutboxRepository>,
) : StaleListHandler,
    AppLockCleanup {

    /** The recipients and list tags a list has already been released to, since the app started or was locked. */
    private val released = java.util.concurrent.ConcurrentHashMap.newKeySet<Pair<String, String>>()

    override suspend fun handleMessage(message: String, newCall: Boolean, tookAway: Boolean) {
        try {
            val json = JSONObject(message)
            if (!InboundChannel.isRatchet(json)) return
            val type = json.optString("type", "")
            val callStart = type == DidCommTypes.GCALL_START
            if (type !in RELAYED_TYPES) return
            val from = json.optString("from", "")
            if (from.isBlank() || !directory.isMain() || (!callStart && dao.ownDevices().isEmpty())) return
            val resolved = sender.resolve(from) ?: return
            // The device that sent it is the one that used the stale list; a frame of a linked device names it as `via`
            val to = json.optString("via", "").ifBlank { from }
            val blob = directory.ownList(resolved.ourDid)
            val tag = dao.ownListTag(resolved.ourDid)
            val list = if (blob != null && tag != null) blob to tag else null
            // The list the sender missed, when it named another than ours
            val missed = list?.takeIf { json.optString("dl", "") != it.second }
            var owed = dao.ownDevices()
            if (missed == null) {
                // A device is served by the sender once our signed list names its DID, not once it is filed
                val named = list?.let { DeviceListBlob.devicesOf(it.first) }.orEmpty().toSet()
                owed = owed.filterNot { device -> dao.devicesOfOwn(device.id).any { it.rootDid == resolved.ourDid && it.deviceDid in named } }
                if (owed.isEmpty()) return
            }
            // A hidden chat is each device's own: it is relayed for a stale list only, and at Maximum only to a device that has a DID in it
            if (resolved.conversation.isHidden) {
                if (missed == null) return
                if (routes.perConversation()) owed = owed.filter { device -> dao.devicesOfOwn(device.id).any { it.rootDid == resolved.ourDid } }
            }

            // The document holds a structured body decoded; an inner message carries it as text (protocol 4.9)
            val body = json.opt("body")
            val inner = JSONObject()
                .put("id", json.getString("id"))
                .put("type", type)
                .put("body", body?.toString().orEmpty())
            outbox.relay(resolved.conversation.id, from, InboundReceivedAt.timestampOf(json, clock.nowMillis()), inner.toString(), owed, tookAway)
            if (missed == null) return
            val (missedBlob, missedTag) = missed

            // A row already queued is current, and may carry a new device's bundle: it is never replaced by one without
            if (control.queuedAt(ControlOutboxKind.DEVICES.name, resolved.conversation.id, "", "", to) == null) {
                control.enqueue(
                    MessageControlOutboxEntity(
                        kind = ControlOutboxKind.DEVICES.name,
                        conversationId = resolved.conversation.id,
                        targetSenderDid = "",
                        targetWireId = "",
                        recipientDid = to,
                        queuedAt = clock.nowMillis(),
                        payload = DeviceFrames.devicesBody(DevicesFrame(missedBlob, emptyList())).toString(),
                    ),
                )
            }
            // Only a call new here or a live message, and once for each recipient and list: what is sent again and again makes this phone answer once
            val due = if (callStart) newCall else isLive(json)
            if (due && !routes.perConversation() && released.add(to to missedTag)) {
                var went = false
                try {
                    outboxFlush.get().releaseDevices(resolved.conversation.id, to)
                    went = control.queuedAt(ControlOutboxKind.DEVICES.name, resolved.conversation.id, "", "", to) == null
                } finally {
                    // Spent only by a row that went: one that could not leave is tried again by the next
                    if (!went) released.remove(to to missedTag)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: JSONException) {
            Logger.d(TAG, "Unreadable message ignored by the list relay")
        }
    }

    override suspend fun onLocked() = released.clear()

    private fun isLive(json: JSONObject) = InboundReceivedAt.of(json)?.let { abs(clock.nowMillis() - it) <= LIVE_MS } == true

    private companion object {
        const val TAG = "SYNC_FLOW"
        const val LIVE_MS = 10_000L
        val RELAYED_TYPES = RoomSyncStore.RELAYED_TYPES
    }
}
