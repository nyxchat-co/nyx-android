package com.nyx.nyxchat.ui.calls

import com.nyx.nyxchat.domain.call.CallLogRow
import com.nyx.nyxchat.domain.call.model.CallDirection
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallOutcome
import com.nyx.nyxchat.ui.call.callDurationText
import com.nyx.nyxchat.ui.chat.FloatingDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

class CallDayTest {
    private val zone = ZoneId.of("UTC")
    private val now = ZonedDateTime.of(2026, 12, 5, 12, 0, 0, 0, zone).toInstant().toEpochMilli()

    private fun call(id: String, day: Int, hour: Int) = CallLogRow(
        callId = id,
        conversationId = "c",
        name = "Ana",
        direction = CallDirection.INCOMING,
        media = CallMedia.AUDIO,
        outcome = CallOutcome.ANSWERED,
        startedAtMs = ZonedDateTime.of(2026, 12, day, hour, 0, 0, 0, zone).toInstant().toEpochMilli(),
        durationMs = null,
        canCall = true,
    )

    @Test
    fun `should group newest first calls by day and label today and yesterday`() {
        val rows = listOf(call("a", 5, 11), call("b", 5, 9), call("c", 4, 20), call("d", 1, 8))

        val days = groupByDay(rows, now, zone, Locale.ENGLISH)

        assertEquals(listOf(listOf("a", "b"), listOf("c"), listOf("d")), days.map { day -> day.rows.map { it.callId } })
        assertEquals(FloatingDate.Today, days[0].label)
        assertEquals(FloatingDate.Yesterday, days[1].label)
        assertEquals(FloatingDate.Text("Tuesday"), days[2].label)
    }

    @Test
    fun `should split a day at local midnight`() {
        val rows = listOf(call("late", 5, 0), call("early", 4, 23))

        assertEquals(2, groupByDay(rows, now, zone, Locale.ENGLISH).size)
    }

    @Test
    fun `should write a talk time as m ss, or h mm ss from an hour on`() {
        val cases = listOf(
            null to null,
            0L to "0:00",
            5_000L to "0:05",
            125_000L to "2:05",
            3_599_000L to "59:59",
            3_600_000L to "1:00:00",
            3_725_000L to "1:02:05",
        )
        cases.forEach { (ms, text) ->
            if (text == null) assertNull(callDurationText(ms)) else assertEquals("duration of $ms", text, callDurationText(ms))
        }
    }
}
