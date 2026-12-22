package com.nyx.nyxchat.domain.control.handler

import com.nyx.nyxchat.domain.control.ControlFrameSender
import com.nyx.nyxchat.domain.devices.DeviceFrames
import com.nyx.nyxchat.domain.repository.DeviceListsRepository
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import org.json.JSONException
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Keeps the bundle of a `spare` row (protocol 7.6): a device of a contact parked it so that a device
 * of ours can start a session to it without a round trip. The sender is the device the frame came
 * through, or the root when it came from there.
 */
@Singleton
class IncomingSpareHandler @Inject constructor(
    private val sender: ControlFrameSender,
    private val repository: DeviceListsRepository,
) {

    suspend fun handleMessage(message: String) {
        try {
            val json = JSONObject(message)
            if (json.optString(FIELD_TYPE, "") != DeviceFrames.TYPE_SPARE) return

            val from = json.optString(FIELD_FROM, "")
            if (from.isBlank()) return
            val spare = DeviceFrames.parseSpare(json.opt(FIELD_BODY) as? JSONObject)
            if (spare == null) {
                Logger.d(TAG, "Unreadable spare dropped")
                return
            }
            val resolved = sender.resolve(from)
            if (resolved == null) {
                Logger.d(TAG, "Spare from a sender no conversation takes it from ignored")
                return
            }
            repository.keepSpare(resolved.ourDid, json.optString(FIELD_VIA, from), spare)
        } catch (e: CancellationException) {
            throw e
        } catch (e: JSONException) {
            Logger.d(TAG, "Unreadable spare ignored")
        } catch (e: Exception) {
            Logger.e(TAG, "Exception while handling a spare: ${e.javaClass.simpleName}")
            throw e
        }
    }

    private companion object {
        const val TAG = "DEVICES_FLOW"
        const val FIELD_TYPE = "type"
        const val FIELD_FROM = "from"
        const val FIELD_VIA = "via"
        const val FIELD_BODY = "body"
    }
}
