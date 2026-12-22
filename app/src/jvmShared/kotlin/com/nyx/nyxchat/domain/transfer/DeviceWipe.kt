package com.nyx.nyxchat.domain.transfer

/** Erases every trace of the account from this phone. The one place that knows where those traces are. */
interface DeviceWipe {
    /**
     * Closes Navia and the database, then deletes the Room database, `navia.db`, the attachments,
     * every preferences file and every Android Keystore entry of the app. The process must be
     * restarted afterwards; nothing of the old session works once this returns.
     */
    suspend fun wipe()
}
