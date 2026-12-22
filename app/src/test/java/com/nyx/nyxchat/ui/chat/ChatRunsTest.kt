package com.nyx.nyxchat.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class ChatRunsTest {

    private val minute = 60_000L
    private val midnight = LocalDate.of(2026, 3, 10).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val noon = midnight + 12 * 60 * minute

    private fun msg(sender: String?, at: Long) = RunInput(sender, at)

    private fun pos(joinsPrevious: Boolean, joinsNext: Boolean) = RunPosition(joinsPrevious, joinsNext)

    private data class Case(val name: String, val items: List<RunInput>, val expected: List<RunPosition>)

    @Test
    fun `run positions follow sender, gap, day and system lines`() {
        val cases = listOf(
            Case("empty", emptyList(), emptyList()),
            Case("single message", listOf(msg("a", noon)), listOf(pos(false, false))),
            Case(
                "same sender within the gap",
                listOf(msg("a", noon), msg("a", noon + minute), msg("a", noon + 2 * minute)),
                listOf(pos(false, true), pos(true, true), pos(true, false)),
            ),
            Case(
                "sender change breaks the run",
                listOf(msg("a", noon), msg("b", noon + minute), msg("b", noon + 2 * minute), msg("a", noon + 3 * minute)),
                listOf(pos(false, false), pos(false, true), pos(true, false), pos(false, false)),
            ),
            Case(
                "exactly three minutes still joins",
                listOf(msg("a", noon), msg("a", noon + 3 * minute)),
                listOf(pos(false, true), pos(true, false)),
            ),
            Case(
                "more than three minutes breaks",
                listOf(msg("a", noon), msg("a", noon + 3 * minute + 1)),
                listOf(pos(false, false), pos(false, false)),
            ),
            Case(
                "gap is measured from the previous message, not the run start",
                listOf(msg("a", noon), msg("a", noon + 3 * minute), msg("a", noon + 6 * minute)),
                listOf(pos(false, true), pos(true, true), pos(true, false)),
            ),
            Case(
                "date separator breaks the run",
                listOf(msg("a", midnight - minute), msg("a", midnight + minute)),
                listOf(pos(false, false), pos(false, false)),
            ),
            Case(
                "system message breaks the run",
                listOf(msg("a", noon), msg(null, noon + minute), msg("a", noon + 2 * minute)),
                listOf(pos(false, false), pos(false, false), pos(false, false)),
            ),
        )

        cases.forEach { assertEquals(it.name, it.expected, runPositions(it.items)) }
    }
}
