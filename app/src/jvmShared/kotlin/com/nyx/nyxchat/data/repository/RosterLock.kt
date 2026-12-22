package com.nyx.nyxchat.data.repository

import kotlinx.coroutines.sync.Mutex
import javax.inject.Inject
import javax.inject.Singleton

/** The lock that serialises roster, leave and remove work; the group repository and the DID moves take turns on it. */
@Singleton
class RosterLock @Inject constructor() {
    internal val mutex = Mutex()
}
