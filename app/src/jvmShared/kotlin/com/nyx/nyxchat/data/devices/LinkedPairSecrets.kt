package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import javax.inject.Inject

/** Drops the pair secrets that a main device before 1.0.2 put in the link snapshot: a linked device has no use for them. */
class LinkedPairSecrets @Inject constructor(
    private val devices: DeviceDao,
    private val conversations: ConversationDao,
) {
    /** Tried again when the next session opens, should it fail. */
    suspend fun forget() {
        try {
            if (!devices.isMain()) conversations.clearPairSecrets()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "Pair secrets of a linked device not dropped: ${e.javaClass.simpleName}")
        }
    }

    private companion object {
        const val TAG = "DEVICE_LINK"
    }
}
