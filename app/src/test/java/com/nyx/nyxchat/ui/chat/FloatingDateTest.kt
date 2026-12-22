package com.nyx.nyxchat.ui.chat

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

class FloatingDateTest {

    private val utc = ZoneOffset.UTC

    // Wednesday 25 November 2026, the fake clock
    private fun at(day: Int, hour: Int = 12, minute: Int = 0, second: Int = 0, month: Int = 11, zone: ZoneId = utc): Long = LocalDateTime.of(2026, month, day, hour, minute, second).atZone(zone).toInstant().toEpochMilli()

    private fun label(timestamp: Long, now: Long = at(25), zone: ZoneId = utc, locale: Locale = Locale.ENGLISH) = floatingDateLabel(timestamp, now, zone, locale)

    @Test
    fun `any time today is Today, including the first and last second`() {
        assertEquals(FloatingDate.Today, label(at(25, 0, 0, 0)))
        assertEquals(FloatingDate.Today, label(at(25, 23, 59, 59), now = at(25, 0, 0, 1)))
    }

    @Test
    fun `the second before midnight is Yesterday when the clock has crossed midnight`() {
        assertEquals(FloatingDate.Yesterday, label(at(24, 23, 59, 59), now = at(25, 0, 0, 0)))
        assertEquals(FloatingDate.Yesterday, label(at(24, 0, 0, 0), now = at(25, 23, 59, 59)))
    }

    @Test
    fun `two to six days back is the weekday name in the given language`() {
        assertEquals(FloatingDate.Text("Monday"), label(at(23)))
        assertEquals(FloatingDate.Text("Thursday"), label(at(19), locale = Locale.ENGLISH))
        assertEquals(FloatingDate.Text("Montag"), label(at(23), locale = Locale.GERMAN))
    }

    @Test
    fun `a week back or more is the localized date`() {
        assertEquals(FloatingDate.Text("Nov 18, 2026"), label(at(18)))
        assertEquals(FloatingDate.Text("18.11.2026"), label(at(18), locale = Locale.GERMAN))
        assertEquals(FloatingDate.Text("2026/11/18"), label(at(18), locale = Locale.JAPANESE))
        assertEquals(FloatingDate.Text("Jan 2, 2026"), label(at(2, month = 1)))
    }

    @Test
    fun `the weekday window follows calendar days, not 24 hour spans`() {
        // Six days back by the calendar, seven by the hours: still a weekday
        assertEquals(FloatingDate.Text("Thursday"), label(at(19, 23, 59), now = at(25, 0, 1)))
        // Seven calendar days back, only just over six by the hours: a date
        assertEquals(FloatingDate.Text("Nov 18, 2026"), label(at(18, 23, 59), now = at(25, 0, 1)))
    }

    @Test
    fun `the day boundary is the zone's, not UTC's`() {
        val berlin = ZoneId.of("Europe/Berlin")
        val now = at(25, 0, 30, zone = berlin)
        // 23:30 the day before in Berlin is 22:30 UTC the day before: Yesterday in Berlin, though UTC says the same day as now's 23:30
        assertEquals(FloatingDate.Yesterday, label(at(24, 23, 30, zone = berlin), now = now, zone = berlin))
        assertEquals(FloatingDate.Today, label(at(25, 0, 10, zone = berlin), now = now, zone = berlin))
    }

    @Test
    fun `a message stamped ahead of a clock that is behind is a date, never Today`() {
        assertEquals(FloatingDate.Text("Nov 30, 2026"), label(at(30)))
    }

    private val rows = listOf(
        ChatRow.MessageRow(id = "a", senderId = "s", content = "", time = "", status = com.nyx.nyxchat.domain.model.MessageStatus.SENT, isOwn = false, startsRun = true),
        ChatRow.MessageRow(id = "b", senderId = "s", content = "", time = "", status = com.nyx.nyxchat.domain.model.MessageStatus.SENT, isOwn = false, startsRun = false),
        ChatRow.DateRow(date = "d2", timestamp = 200L),
        ChatRow.MessageRow(id = "c", senderId = "s", content = "", time = "", status = com.nyx.nyxchat.domain.model.MessageStatus.SENT, isOwn = false, startsRun = true),
        ChatRow.DateRow(date = "d1", timestamp = 100L),
        ChatRow.EncryptionNoticeRow,
    )

    @Test
    fun `the topmost visible row takes the date of the separator above its group`() {
        assertEquals(200L, topmostDateTimestamp(rows, listOf(0, 1)))
        assertEquals(100L, topmostDateTimestamp(rows, listOf(1, 2, 3)))
    }

    @Test
    fun `a visible separator is its own date`() {
        assertEquals(200L, topmostDateTimestamp(rows, listOf(1, 2)))
    }

    @Test
    fun `nothing visible, the notice alone or an item past the rows gives no date`() {
        assertNull(topmostDateTimestamp(rows, emptyList()))
        assertNull(topmostDateTimestamp(rows, listOf(5)))
        assertNull(topmostDateTimestamp(rows, listOf(rows.size)))
        assertNull(topmostDateTimestamp(emptyList(), listOf(0)))
    }

    @Test
    fun `the loading-older item past the rows does not hide the date of the rows under it`() {
        assertEquals(100L, topmostDateTimestamp(rows, listOf(3, rows.size)))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `the pill is hidden until the list scrolls, shows at once, and hides 1500 ms after it stops`() = runTest(UnconfinedTestDispatcher()) {
        val scrolling = MutableStateFlow(false)
        val seen = mutableListOf<Boolean>()
        backgroundScope.launch { floatingDateVisible(scrolling).collect { seen += it } }

        advanceTimeBy(5_000)
        assertFalse(seen.lastOrNull() ?: false)

        scrolling.value = true
        assertTrue(seen.last())

        scrolling.value = false
        advanceTimeBy(FLOATING_DATE_HIDE_DELAY_MS - 1)
        assertTrue(seen.last())
        advanceTimeBy(2)
        assertFalse(seen.last())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `scrolling again before the delay ends keeps the pill and restarts the wait`() = runTest(UnconfinedTestDispatcher()) {
        val scrolling = MutableStateFlow(false)
        val seen = mutableListOf<Boolean>()
        backgroundScope.launch { floatingDateVisible(scrolling).collect { seen += it } }

        scrolling.value = true
        scrolling.value = false
        advanceTimeBy(FLOATING_DATE_HIDE_DELAY_MS - 100)
        scrolling.value = true
        advanceTimeBy(FLOATING_DATE_HIDE_DELAY_MS * 3)
        assertTrue(seen.last())

        scrolling.value = false
        advanceTimeBy(FLOATING_DATE_HIDE_DELAY_MS - 1)
        assertTrue(seen.last())
        advanceTimeBy(2)
        assertFalse(seen.last())
        // Only ever one hide per stop: no flicker from the cancelled wait
        assertEquals(listOf(true, false), seen.dropWhile { !it })
    }

    @Test
    fun `a bare Serbian locale names the weekday in Latin, capitalised like Today and Yesterday`() {
        assertEquals(FloatingDate.Text("Ponedeljak"), label(at(23), locale = Locale.forLanguageTag("sr")))
        assertEquals(FloatingDate.Text("Ponedeljak"), label(at(23), locale = Locale.forLanguageTag("sr-Latn")))
        assertEquals(FloatingDate.Text("Понедељак"), label(at(23), locale = Locale.forLanguageTag("sr-Cyrl")))
    }

    @Test
    fun `a bare Serbian locale words the date in Latin too`() {
        val date = (label(at(18), locale = Locale.forLanguageTag("sr")) as FloatingDate.Text).value
        assertTrue(date, date.none { it in 'А'..'я' })
    }

    @Test
    fun `weekdays start with a capital in languages whose names are lowercase in a sentence`() {
        assertEquals(FloatingDate.Text("Lunes"), label(at(23), locale = Locale.forLanguageTag("es")))
        assertEquals(FloatingDate.Text("Lundi"), label(at(23), locale = Locale.FRENCH))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a drag and the fling after it are the user's scrolling, and the list coming to rest ends it`() = runTest(UnconfinedTestDispatcher()) {
        val dragged = MutableStateFlow(false)
        val scrolling = MutableStateFlow(false)
        val seen = mutableListOf<Boolean>()
        backgroundScope.launch { userScrolling(dragged, scrolling).collect { seen += it } }

        dragged.value = true
        scrolling.value = true
        assertTrue(seen.last())
        dragged.value = false
        assertTrue("the fling after the finger lifts", seen.last())
        scrolling.value = false
        assertFalse(seen.last())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a scroll nobody dragged leaves the pill hidden`() = runTest(UnconfinedTestDispatcher()) {
        val dragged = MutableStateFlow(false)
        val scrolling = MutableStateFlow(false)
        val shown = mutableListOf<Boolean>()
        backgroundScope.launch { floatingDateVisible(userScrolling(dragged, scrolling)).collect { shown += it } }

        // The list following a new message to the bottom
        scrolling.value = true
        advanceTimeBy(500)
        scrolling.value = false
        advanceTimeBy(FLOATING_DATE_HIDE_DELAY_MS * 2)

        assertFalse(shown.any { it })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a drag after a programmatic scroll shows the pill`() = runTest(UnconfinedTestDispatcher()) {
        val dragged = MutableStateFlow(false)
        val scrolling = MutableStateFlow(true)
        val seen = mutableListOf<Boolean>()
        backgroundScope.launch { userScrolling(dragged, scrolling).collect { seen += it } }
        assertFalse(seen.last())

        dragged.value = true
        assertTrue(seen.last())
    }
}
