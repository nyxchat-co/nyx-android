package com.nyx.nyxchat.ui.transfer

import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.devices.HistoryState
import org.junit.Assert.assertEquals
import org.junit.Test

class LinkedHistoryLinesTest {

    @Test
    fun `the last stage says the messages are being received only while they are`() {
        val waiting = HistoryLines(R.string.linked_history_waiting, R.string.linked_history_open)
        val unreachable = HistoryLines(R.string.linked_history_unreachable, R.string.linked_history_hint)
        val stillThere = HistoryLines(R.string.linked_history_still_there, R.string.linked_history_hint)
        val receiving = HistoryLines(R.string.linked_history_receiving, null)
        val expected = mapOf(
            null to waiting,
            HistoryState.TRYING to waiting,
            HistoryState.WAITING to waiting,
            HistoryState.ASKING to waiting,
            HistoryState.ON_TAP to stillThere,
            HistoryState.UNSURE to stillThere,
            HistoryState.FAILED to HistoryLines(R.string.linked_history_failed, R.string.linked_history_open),
            HistoryState.NO_SPACE to HistoryLines(R.string.linked_history_failed, R.string.backup_error_no_space),
            HistoryState.UNREACHABLE to unreachable,
            HistoryState.BLOCKED to unreachable,
            HistoryState.RECEIVING to receiving,
            HistoryState.SETTLED to receiving,
        )

        assertEquals(expected, (HistoryState.entries + null).associateWith(::linkedHistoryLines))
    }
}
