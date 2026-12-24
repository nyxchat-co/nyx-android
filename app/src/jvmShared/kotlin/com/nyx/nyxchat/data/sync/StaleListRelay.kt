package com.nyx.nyxchat.data.sync

import com.nyx.nyxchat.data.devices.DeviceDirectory
import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.data.local.database.dao.MessageControlOutboxDao
import com.nyx.nyxchat.data.local.database.entity.ControlOutboxKind
import com.nyx.nyxchat.data.local.database.entity.MessageControlOutboxEntity
import com.nyx.nyxchat.domain.control.ControlFrameSender
import com.nyx.nyxchat.domain.devices.DeviceFrames
import com.nyx.nyxchat.domain.devices.DevicesFrame
import com.nyx.nyxchat.domain.model.InboundChannel
import com.nyx.nyxchat.domain.model.InboundReceivedAt
import com.nyx.nyxchat.domain.storage.StorageClock
import com.nyx.nyxchat.domain.sync.StaleListHandler
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import org.json.JSONException
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Heals a sender whose view of our devices is stale (protocol 5.4). Every inner message carries `dl`,
 * the tag of the list of our devices the sender used. The main device always receives; when that tag is
 * not the tag of the list it holds, it relays the message to our linked devices as a `recv` item
 * (they deduplicate it with the copy the sender did send them) and owes the sender the list as a quiet
 * `devices` row, which rides behind the sender's next frame. A linked device relays nothing, and an
 * account that has no list has no one to relay to.
 */
@Singleton
class StaleListRelay @Inject constructor(
    private val directory: DeviceDirectory,
    private val dao: DeviceDao,
    private val outbox: SyncOutbox,
    private val sender: ControlFrameSender,
    private val control: MessageControlOutboxDao,
    private val clock: StorageClock,
) : StaleListHandler {

    override suspend fun handleMessage(message: String) {
        try {
            val json = JSONObject(message)
            if (!InboundChannel.isRatchet(json)) return
            if (json.optString("type", "") !in RELAYED_TYPES) return
            val from = json.optString("from", "")
            if (from.isBlank() || !directory.isMain() || dao.ownDevices().isEmpty()) return
            val resolved = sender.resolve(from) ?: return
            // The device that sent it is the one that used the stale list; a frame of a linked device names it as `via`
            val to = json.optString("via", "").ifBlank { from }
            val blob = directory.ownList(resolved.ourDid) ?: return
            val tag = dao.ownListTag(resolved.ourDid) ?: return
            if (json.optString("dl", "") == tag) return

            // The document holds a structured body decoded; an inner message carries it as text (protocol 4.9)
            val body = json.opt("body")
            val inner = JSONObject()
                .put("id", json.getString("id"))
                .put("type", json.getString("type"))
                .put("body", body?.toString().orEmpty())
            outbox.relay(resolved.conversation.id, from, InboundReceivedAt.timestampOf(json, clock.nowMillis()), inner.toString())
            control.enqueue(
                MessageControlOutboxEntity(
                    kind = ControlOutboxKind.DEVICES.name,
                    conversationId = resolved.conversation.id,
                    targetSenderDid = "",
                    targetWireId = "",
                    recipientDid = to,
                    queuedAt = clock.nowMillis(),
                    payload = DeviceFrames.devicesBody(DevicesFrame(blob, emptyList())).toString(),
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: JSONException) {
            Logger.d(TAG, "Unreadable message ignored by the list relay")
        }
    }

    private companion object {
        const val TAG = "SYNC_FLOW"
        val RELAYED_TYPES = RoomSyncStore.RELAYED_TYPES
    }
}
