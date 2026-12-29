package com.nyx.nyxchat.ui.gcall

import com.nyx.nyxchat.domain.gcall.GroupCallFailure
import com.nyx.nyxchat.domain.gcall.GroupCallPhase
import com.nyx.nyxchat.domain.gcall.GroupCallState
import org.junit.Assert.assertEquals
import org.junit.Test

/** Where the person is after a group call. */
class ChatAfterCallTest {
    private class Row(
        val case: String,
        val chat: String?,
        val call: GroupCallState = ended,
        val answeredClosed: Boolean = true,
        val inFront: Boolean = true,
        val phoneLocked: Boolean = false,
    )

    @Test
    fun `the chat opens after a call that was in front, connected and answered with the app closed`() {
        listOf(
            Row("hung up or over", "group"),
            Row("dropped after it had connected", "group", ended.copy(failure = GroupCallFailure.MEDIA)),
            Row("never connected", null, ended.copy(connectedAtElapsedMs = null, failure = GroupCallFailure.UNAVAILABLE)),
            Row("no call: a ring that was declined, missed or hung up before the join", null, GroupCallState()),
            Row("still on", null, ended.copy(phase = GroupCallPhase.ACTIVE)),
            Row("the app was open, or the call did not come from its ring", null, answeredClosed = false),
            Row("another app is in front", null, inFront = false),
            Row("the phone is locked", null, phoneLocked = true),
        ).forEach { assertEquals(it.case, it.chat, chatAfterCall(it.call, it.answeredClosed, it.inFront, it.phoneLocked)) }
    }

    private companion object {
        val ended = GroupCallState(GroupCallPhase.ENDED, callId = "call", groupId = "group", connectedAtElapsedMs = 1)
    }
}
