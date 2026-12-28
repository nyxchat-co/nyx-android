package com.nyx.nyxchat.ui.call

import com.nyx.nyxchat.domain.call.CallIds
import com.nyx.nyxchat.domain.call.model.CallDirection
import com.nyx.nyxchat.domain.call.model.CallEnded
import com.nyx.nyxchat.domain.call.model.CallFailure
import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.domain.call.model.CallOutcome
import com.nyx.nyxchat.domain.call.model.CallPeer
import com.nyx.nyxchat.domain.call.model.CallPhase
import com.nyx.nyxchat.domain.call.model.CallPresentation
import com.nyx.nyxchat.domain.call.model.CallState
import com.nyx.nyxchat.domain.call.model.CallView
import com.nyx.nyxchat.domain.call.model.GroupHandOver
import com.nyx.nyxchat.domain.call.model.LivePeers
import org.junit.Assert.assertEquals
import org.junit.Test

/** Where the person is after a 1:1 call. */
class ChatAfterCallTest {
    private class Window(var nyxOpen: Boolean) {
        var starts = 0
        var last = CallState()
        val after = ChatAfterCall({ nyxOpen }, { starts })

        fun goesTo(state: CallState) {
            last = state
            after.follow(state)
        }

        fun rings(call: CallId = ANA) = goesTo(state(CallPhase.RINGING, call))
        fun pin() = after.onPinAccepted()
        fun connects(call: CallId = ANA, direction: CallDirection = CallDirection.INCOMING) {
            goesTo(state(CallPhase.CONNECTING, call, direction))
            goesTo(state(CallPhase.ACTIVE, call, direction, connectedAt = 1))
        }
        fun ends(failure: CallFailure? = null) = goesTo(CallState(CallPhase.ENDED, ended = CallEnded(CallOutcome.ANSWERED, null, failure)))
        fun opensNyx() {
            nyxOpen = true
            starts++
        }
    }

    private class Row(val case: String, val chat: String?, val nyxOpen: Boolean = false, val inFront: Boolean = true, val events: Window.() -> Unit)

    @Test
    fun `the chat opens after a call that was answered here with Nyx closed or locked`() {
        listOf(
            Row("Nyx closed", "ana") {
                rings()
                pin()
                connects()
                ends()
            },
            Row("Nyx closed, its session still open", "ana") {
                rings()
                connects()
                ends()
            },
            Row("Nyx locked behind the call", "ana", nyxOpen = true) {
                rings()
                pin()
                connects()
                ends()
            },
            Row("Nyx open", null, nyxOpen = true) {
                rings()
                connects()
                ends()
            },
            Row("Nyx opened during the call", null) {
                rings()
                pin()
                connects()
                opensNyx()
                ends()
            },
            Row("Nyx, locked before, opened during the call", null, nyxOpen = true) {
                rings()
                pin()
                connects()
                opensNyx()
                ends()
            },
            Row("another app in front", null, inFront = false) {
                rings()
                pin()
                connects()
                ends()
            },
            Row("missed or declined", null) {
                rings()
                ends()
            },
            Row("gone before it connected", null) {
                rings()
                pin()
                goesTo(state(CallPhase.CONNECTING))
                ends(CallFailure.MEDIA)
            },
            Row("needs a subscription", null) {
                rings()
                pin()
                ends(CallFailure.NEEDS_SUBSCRIPTION)
            },
            Row("placed here", null) {
                goesTo(CallState())
                connects(direction = CallDirection.OUTGOING)
                ends()
            },
            Row("on before the window opened", null) {
                connects()
                ends()
            },
            Row("the ring became a group call", null) {
                rings()
                pin()
                goesTo(CallState(handOver = GroupHandOver("group")))
            },
            Row("a second caller rings on", null) {
                rings()
                pin()
                connects()
                rings(BEN)
            },
            Row("a second caller was declined", "ana") {
                rings()
                pin()
                connects()
                rings(BEN)
                ends()
            },
            Row("a second caller was answered", "ben") {
                rings()
                pin()
                connects()
                connects(BEN)
                ends()
            },
        ).forEach { row ->
            assertEquals(row.case, row.chat, Window(row.nyxOpen).apply(row.events).run { after.chat(last, row.inFront) })
        }
    }

    private companion object {
        val ANA = CallIds.LOW_ID
        val BEN = CallIds.HIGH_ID

        // As on a locked phone, where the view names no chat
        fun state(phase: CallPhase, call: CallId = ANA, direction: CallDirection = CallDirection.INCOMING, connectedAt: Long? = null) = CallState(
            phase,
            CallView(call, direction, CallPresentation.GENERIC, null, null, null, null, null, false, connectedAtMs = connectedAt),
            livePeers = LivePeers(listOf(CallPeer(if (call == ANA) "ana" else "ben", "ours", "theirs"))),
        )
    }
}
