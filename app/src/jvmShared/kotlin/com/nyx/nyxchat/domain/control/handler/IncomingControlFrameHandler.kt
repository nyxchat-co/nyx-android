package com.nyx.nyxchat.domain.control.handler

import com.nyx.nyxchat.domain.sync.StaleListHandler
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The one handler the inbound pipeline registers for the control frames: `chat-timer`, `reaction`,
 * `pin`, `message-edit`, `message-delete`, `chat-delete`, `contact-confirm`, `contact-merge`, `profile`, `group-info`, `gcall-start`,
 * `gcall-end`, `devices`, `spare` and `sync`, and the relay that heals a sender with a stale device list. Every handler sees every frame, so each of the fifteen checks
 * the type and returns at once for any other; they are independent, and a failure of one
 * propagates, so the inbound journal keeps the frame and runs it again.
 */
@Singleton
class IncomingControlFrameHandler @Inject constructor(
    private val chatTimer: IncomingChatTimerHandler,
    private val reaction: IncomingReactionHandler,
    private val pin: IncomingPinHandler,
    private val messageEdit: IncomingMessageEditHandler,
    private val messageDelete: IncomingMessageDeleteHandler,
    private val chatDelete: IncomingChatDeleteHandler,
    private val contactConfirm: IncomingContactConfirmHandler,
    private val contactMerge: IncomingContactMergeHandler,
    private val profile: IncomingProfileHandler,
    private val groupInfo: IncomingGroupInfoHandler,
    private val groupCall: IncomingGroupCallHandler,
    private val devices: IncomingDevicesHandler,
    private val spare: IncomingSpareHandler,
    private val sync: IncomingSyncHandler,
    private val staleList: StaleListHandler,
) {

    suspend fun handleMessage(message: String) {
        chatTimer.handleMessage(message)
        reaction.handleMessage(message)
        pin.handleMessage(message)
        messageEdit.handleMessage(message)
        val tookAway = messageDelete.handleMessage(message)
        chatDelete.handleMessage(message)
        contactConfirm.handleMessage(message)
        contactMerge.handleMessage(message)
        profile.handleMessage(message)
        groupInfo.handleMessage(message)
        val newCall = groupCall.handleMessage(message)
        devices.handleMessage(message)
        spare.handleMessage(message)
        sync.handleMessage(message)
        staleList.handleMessage(message, newCall, tookAway)
    }
}
