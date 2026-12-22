package com.nyx.nyxchat.domain.transfer

/**
 * A one-shot mark, written right after the wipe of an old install and before the restart, so the
 * next start knows it follows that wipe. If old data is still there then, the wipe did not work
 * and the app does not wipe and restart again: it asks the user to clear its data.
 */
interface WipeMarker {
    suspend fun isSet(): Boolean

    /** Written after the wipe, which deletes every earlier mark. */
    suspend fun set()

    suspend fun clear()
}
