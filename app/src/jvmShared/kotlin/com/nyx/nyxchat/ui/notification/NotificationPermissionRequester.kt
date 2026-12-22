package com.nyx.nyxchat.ui.notification

import com.nyx.nyxchat.domain.notification.NotificationPermissionPrompter
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.receiveAsFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [NotificationPermissionPrompter] for `MainActivity`, which owns the permission launcher and
 * collects [requests] while it is started. A request made while no activity is started waits for
 * the next one; a second request before then is the same request. The launcher hands the user's
 * answer back through [onResult].
 */
@Singleton
class NotificationPermissionRequester
@Inject
constructor() : NotificationPermissionPrompter {
    private val channel = Channel<Unit>(Channel.CONFLATED)

    private val grantEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    val requests: Flow<Unit> = channel.receiveAsFlow()

    override val grants: Flow<Unit> = grantEvents.asSharedFlow()

    override fun requestNotificationPermission() {
        channel.trySend(Unit)
    }

    /** The user's answer to the dialog: a grant goes to [grants], a denial nowhere. */
    fun onResult(granted: Boolean) {
        if (granted) grantEvents.tryEmit(Unit)
    }
}
