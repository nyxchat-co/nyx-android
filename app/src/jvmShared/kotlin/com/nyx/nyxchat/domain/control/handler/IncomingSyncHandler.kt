package com.nyx.nyxchat.domain.control.handler

import com.nyx.nyxchat.domain.devices.LinkFrameHandler
import com.nyx.nyxchat.domain.devices.LinkFrames
import com.nyx.nyxchat.domain.sync.SentSync
import com.nyx.nyxchat.domain.sync.SyncFrameApplier
import com.nyx.nyxchat.domain.sync.SyncWire
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import org.json.JSONException
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/** Hands a `navia/1.0/sync` frame (protocol 7.7) to [SyncFrameApplier], and a `link`, `link-accept` or `link-refused` frame (7.6) to [links]. A failure propagates, so the inbound journal runs the frame again; every item is idempotent. */
@Singleton
class IncomingSyncHandler @Inject constructor(
    private val applier: SyncFrameApplier,
    private val links: LinkFrameHandler = LinkFrameHandler.None,
    private val sync: dagger.Lazy<SentSync> = dagger.Lazy { SentSync.None },
) {

    suspend fun handleMessage(message: String) {
        try {
            val json = JSONObject(message)
            val type = json.optString("type", "")
            val from = json.optString("from", "")
            if (from.isBlank()) return
            when (type) {
                SyncWire.TYPE -> applier.apply(from, json.optJSONArray("to")?.optString(0).orEmpty(), json.opt("body"), json.optString("via", "").ifBlank { null })
                // The first frames of a link pair arrive on the pair the items do
                LinkFrames.TYPE_LINK, LinkFrames.TYPE_ACCEPT, LinkFrames.TYPE_REFUSED -> links.take(type, from, json.optJSONArray("to")?.optString(0).orEmpty(), json.optJSONObject("body"))
                else -> return
            }
            sync.get().linkPairHeard()
        } catch (e: CancellationException) {
            throw e
        } catch (e: JSONException) {
            Logger.d(TAG, "Unreadable sync frame ignored")
        } catch (e: Exception) {
            Logger.e(TAG, "Exception while handling a sync frame: ${e.javaClass.simpleName}")
            throw e
        }
    }

    private companion object {
        const val TAG = "SYNC_FLOW"
    }
}
