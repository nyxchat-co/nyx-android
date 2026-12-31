package com.nyx.nyxchat.ui.setup

import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.devices.HistoryState
import org.junit.Assert.assertEquals
import org.junit.Test

class DesktopHistoryLinesTest {

    @Test
    fun `the last stage says what it waits for, and names the Local Network setting only on a Mac`() {
        val waiting = DesktopHistoryLines(R.string.desktop_history_waiting, R.string.desktop_history_open)
        val receiving = DesktopHistoryLines(R.string.linked_history_receiving, R.string.desktop_setup_arriving_hint)
        for ((onMac, unreachable, blocked) in listOf(
            Triple(
                true,
                DesktopHistoryLines(R.string.desktop_history_unreachable, R.string.desktop_history_hint_mac),
                DesktopHistoryLines(R.string.desktop_history_blocked, R.string.desktop_history_blocked_hint),
            ),
            DesktopHistoryLines(R.string.desktop_history_unreachable, R.string.desktop_history_hint).let { Triple(false, it, it) },
        )) {
            val stillThere = DesktopHistoryLines(R.string.desktop_history_still_there, unreachable.hint)
            val expected = mapOf(
                null to waiting,
                HistoryState.TRYING to waiting,
                HistoryState.WAITING to waiting,
                HistoryState.ASKING to waiting,
                HistoryState.ON_TAP to stillThere,
                HistoryState.UNSURE to stillThere,
                HistoryState.FAILED to DesktopHistoryLines(R.string.linked_history_failed, R.string.desktop_history_open),
                HistoryState.NO_SPACE to DesktopHistoryLines(R.string.linked_history_failed, R.string.desktop_setup_no_space),
                HistoryState.UNREACHABLE to unreachable,
                HistoryState.BLOCKED to blocked,
                HistoryState.RECEIVING to receiving,
                HistoryState.SETTLED to receiving,
            )

            assertEquals(expected, (HistoryState.entries + null).associateWith { desktopHistoryLines(it, onMac) })
        }
    }
}
