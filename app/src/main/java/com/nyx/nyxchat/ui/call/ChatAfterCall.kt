package com.nyx.nyxchat.ui.call

import android.app.Activity
import androidx.lifecycle.ViewModel
import com.nyx.nyxchat.domain.call.model.CallDirection
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.model.CallState
import com.nyx.nyxchat.domain.gcall.GroupCallOrigin
import com.nyx.nyxchat.ui.StartedActivities
import com.nyx.nyxchat.ui.notification.PendingChatRequestStore
import com.nyx.nyxchat.ui.share.ShareIntake

/**
 * Where the person goes when the calls of one window are over: to the chat of the last one that was answered in it and connected, if Nyx was
 * closed or locked then, and otherwise back to where they were. A ViewModel, so that a recreated window still knows. The 1:1 window
 * [follow]s its calls; the group window notes how it joined and decides as it closes (`chatAfterCall` there).
 */
internal class ChatAfterCall(
    private val appIsOpen: () -> Boolean = { StartedActivities.appIsOpen },
    private val appStarts: () -> Int = { StartedActivities.appStarts },
) : ViewModel() {
    private var before: CallState? = null
    private var chat: String? = null

    /** [appStarts] when a call was answered with Nyx closed or locked; null while none was. */
    private var startsAtAnswer: Int? = null

    /** The group call of the window was answered from its ring while Nyx had no window of its own to go back to. */
    var groupAnsweredClosed = false
        private set

    fun onGroupJoin(origin: GroupCallOrigin) {
        groupAnsweredClosed = origin == GroupCallOrigin.RING && !appIsOpen()
    }

    fun onPinAccepted() {
        startsAtAnswer = appStarts()
    }

    fun follow(state: CallState) {
        val call = state.call
        if (call?.direction == CallDirection.INCOMING && state.isEngaged) {
            // A window that opens over a call that is on did not answer it
            val answered = before?.let { !it.isEngaged || it.call?.callId != call.callId } == true
            if (answered && !appIsOpen()) startsAtAnswer = appStarts()
            // Not from the view, which names no chat once the phone is locked
            if (call.connectedAtMs != null) chat = state.livePeers.peers.first().conversationId
        }
        before = state
    }

    /** The chat to open as the window closes on [state], [inFront] or not, or null. */
    fun chat(state: CallState, inFront: Boolean): String? {
        val openedSince = appIsOpen() && appStarts() != startsAtAnswer
        return chat?.takeIf { startsAtAnswer != null && !openedSince && inFront && state.phase == CallPhase.ENDED }
    }
}

/** Opens Nyx on [chat], behind its own lock. The request is kept in memory as a notification's chat is, so the intent names nothing. */
internal fun Activity.openChatAfterCall(chat: String, requests: PendingChatRequestStore) {
    requests.offer(chat)
    startActivity(ShareIntake.launchOf(this, null))
}
