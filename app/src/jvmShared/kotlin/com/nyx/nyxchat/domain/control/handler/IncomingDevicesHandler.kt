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
 * Applies a `devices` row (protocol 7.6): the signed list of a contact's linked devices. Only the
 * root itself sends one, so a row that came through a device DID is dropped; the list is applied
 * only if the root signed it and it is newer than the one we hold ([DeviceListsRepository.applyRow]).
 */
@Singleton
class IncomingDevicesHandler @Inject constructor(
    private val sender: ControlFrameSender,
    private val repository: DeviceListsRepository,
) {

    suspend fun handleMessage(message: String) {
        try {
            val json = JSONObject(message)
            if (json.optString(FIELD_TYPE, "") != DeviceFrames.TYPE_DEVICES) return

            val from = json.optString(FIELD_FROM, "")
            if (from.isBlank() || json.has(FIELD_VIA)) return
            val frame = DeviceFrames.parseDevices(json.opt(FIELD_BODY) as? JSONObject)
            if (frame == null) {
                Logger.d(TAG, "Unreadable devices row dropped")
                return
            }
            val resolved = sender.resolve(from)
            if (resolved == null) {
                Logger.d(TAG, "Devices row from a sender no conversation takes it from ignored")
                return
            }
            val applied = repository.applyRow(resolved.ourDid, from, frame)
            Logger.d(TAG, "Devices row ${if (applied) "applied" else "left"}")
        } catch (e: CancellationException) {
            throw e
        } catch (e: JSONException) {
            Logger.d(TAG, "Unreadable devices row ignored")
        } catch (e: Exception) {
            Logger.e(TAG, "Exception while handling a devices row: ${e.javaClass.simpleName}")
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
