package com.nyx.nyxchat.ui.call

import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.call.model.CallDirection.INCOMING
import com.nyx.nyxchat.domain.call.model.CallDirection.OUTGOING
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallOutcome
import com.nyx.nyxchat.domain.model.ConversationCall
import com.nyx.nyxchat.ui.icons.NyxIcons
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class CallRowLookTest {

    @Test
    fun `should pick the glyph from the call's direction and outcome`() {
        val cases = listOf(
            Triple(INCOMING, CallOutcome.ANSWERED, NyxIcons.PhoneIncoming),
            Triple(OUTGOING, CallOutcome.ANSWERED, NyxIcons.PhoneOutgoing),
            Triple(OUTGOING, CallOutcome.CANCELLED, NyxIcons.PhoneOutgoing),
            Triple(OUTGOING, CallOutcome.BUSY, NyxIcons.PhoneOutgoing),
            Triple(OUTGOING, CallOutcome.MISSED, NyxIcons.PhoneOutgoing),
            Triple(INCOMING, CallOutcome.MISSED, NyxIcons.PhoneX),
            Triple(INCOMING, CallOutcome.CANCELLED, NyxIcons.PhoneX),
            Triple(INCOMING, CallOutcome.DECLINED, NyxIcons.PhoneOff),
            Triple(OUTGOING, CallOutcome.DECLINED, NyxIcons.PhoneOff),
            Triple(OUTGOING, CallOutcome.FAILED, NyxIcons.PhoneOutgoing),
            Triple(INCOMING, CallOutcome.FAILED, NyxIcons.PhoneX),
        )
        cases.forEach { (direction, outcome, glyph) ->
            assertSame("glyph of $direction $outcome", glyph, callOutcomeGlyph(direction, outcome))
        }
    }

    @Test
    fun `should show the camera on a video call row and the outcome glyph on a voice one`() {
        assertSame(NyxIcons.Video, callRowGlyph(ConversationCall(INCOMING, CallMedia.VIDEO, CallOutcome.MISSED, 1L)))
        assertSame(NyxIcons.PhoneX, callRowGlyph(ConversationCall(INCOMING, CallMedia.AUDIO, CallOutcome.MISSED, 1L)))
    }

    @Test
    fun `should word a call from its direction and outcome without ever saying failed`() {
        val unanswered = R.string.call_log_unanswered
        val missed = R.string.call_log_missed
        val cases = listOf(
            Triple(OUTGOING, CallOutcome.FAILED, unanswered),
            Triple(OUTGOING, CallOutcome.CANCELLED, unanswered),
            Triple(INCOMING, CallOutcome.FAILED, missed),
            Triple(INCOMING, CallOutcome.CANCELLED, missed),
            Triple(INCOMING, CallOutcome.MISSED, missed),
            Triple(OUTGOING, CallOutcome.MISSED, unanswered),
            Triple(INCOMING, CallOutcome.DECLINED, R.string.call_log_declined),
            Triple(OUTGOING, CallOutcome.BUSY, R.string.call_log_busy),
            Triple(INCOMING, CallOutcome.ANSWERED, R.string.call_log_incoming),
            Triple(OUTGOING, CallOutcome.ANSWERED, R.string.call_log_outgoing),
        )
        cases.forEach { (direction, outcome, res) ->
            assertEquals("text of $direction $outcome", res, callOutcomeTextRes(direction, outcome))
        }
    }
}
