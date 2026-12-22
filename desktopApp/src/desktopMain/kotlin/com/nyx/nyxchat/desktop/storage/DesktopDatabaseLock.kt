package com.nyx.nyxchat.desktop.storage

import com.nyx.nyxchat.domain.auth.DatabaseLock
import javax.inject.Inject
import javax.inject.Singleton

/** A lock on desktop starts a new process, so closing for the lock is closing what holds a file of the data directory. */
@Singleton
class DesktopDatabaseLock @Inject constructor(private val open: OpenFiles) : DatabaseLock {
    override suspend fun closeForLock() = open.closeAll()
}
