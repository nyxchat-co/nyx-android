package com.nyx.nyxchat.data.attachments.transfer

import com.nyx.nyxchat.domain.model.ConversationType

/**
 * The two queues of the transfer layer (`docs/protocols/attachments.md`, "On the device"): the main account's, which the
 * platform's transfer jobs run, and the whistle threads', which run in the foreground only
 * ([WhistleTransfers]). A message is in the lane of its conversation: a whistle thread's items are
 * never read by a pass of the main lane, so no job, notification or main-socket wait is made for
 * them, and the main account's items are never read by the whistle lane.
 */
enum class TransferLane {
    MAIN,
    WHISTLE,
    ;

    companion object {
        /** The lane of a conversation of [type]; a conversation whose type is unknown is the main lane's, as before. */
        fun of(type: ConversationType?): TransferLane = if (type == ConversationType.WHISTLE) WHISTLE else MAIN
    }
}
