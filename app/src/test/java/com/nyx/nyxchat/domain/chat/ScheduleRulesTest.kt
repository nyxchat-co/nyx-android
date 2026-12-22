package com.nyx.nyxchat.domain.chat

import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** [ScheduleRules]: which chats take a scheduled message, which times are refused, and the presets. */
class ScheduleRulesTest {

    private fun conversation(type: ConversationType, status: ConversationStatus = ConversationStatus.ACTIVE) = Conversation(
        id = "c",
        name = null,
        participants = emptyList(),
        lastMessage = null,
        unreadCount = 0,
        isPinned = false,
        createdAt = 0,
        updatedAt = 0,
        type = type,
        status = status,
        avatarUrl = null,
    )

    private fun millis(zone: ZoneId, year: Int, month: Int, day: Int, hour: Int, minute: Int = 0) = LocalDateTime.of(year, month, day, hour, minute).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun `should take a scheduled message in an active direct chat or group`() {
        assertTrue(ScheduleRules.takes(conversation(ConversationType.DIRECT)))
        assertTrue(ScheduleRules.takes(conversation(ConversationType.GROUP)))
    }

    @Test
    fun `should refuse a whistle thread, the note to self, a chat not active and no chat`() {
        assertFalse(ScheduleRules.takes(conversation(ConversationType.WHISTLE)))
        assertFalse(ScheduleRules.takes(conversation(ConversationType.NOTE_TO_SELF)))
        assertFalse(ScheduleRules.takes(conversation(ConversationType.DIRECT, ConversationStatus.PENDING)))
        assertFalse(ScheduleRules.takes(conversation(ConversationType.GROUP, ConversationStatus.CLOSED)))
        assertFalse(ScheduleRules.takes(null))
    }

    @Test
    fun `should refuse a time that is not strictly in the future`() {
        assertTrue(ScheduleRules.isAcceptable(at = 1_001, now = 1_000))
        assertFalse("now is not ahead", ScheduleRules.isAcceptable(at = 1_000, now = 1_000))
        assertFalse(ScheduleRules.isAcceptable(at = 999, now = 1_000))
    }

    @Test
    fun `should offer later today three hours ahead rounded up to the full hour`() {
        val zone = ZoneId.of("Europe/Belgrade")

        // 10:20 + 3 h = 13:20, rounded up to 14:00
        assertEquals(millis(zone, 2026, 11, 26, 14), ScheduleRules.laterToday(millis(zone, 2026, 11, 26, 10, 20), zone))
        // on the hour it stays: 10:00 + 3 h = 13:00
        assertEquals(millis(zone, 2026, 11, 26, 13), ScheduleRules.laterToday(millis(zone, 2026, 11, 26, 10, 0), zone))
    }

    @Test
    fun `should not offer later today when it would be tomorrow`() {
        val zone = ZoneId.of("Europe/Belgrade")

        assertNull(ScheduleRules.laterToday(millis(zone, 2026, 11, 26, 21, 5), zone))
        assertNull(ScheduleRules.laterToday(millis(zone, 2026, 11, 26, 23, 59), zone))
    }

    @Test
    fun `should offer tomorrow morning at eight on the calendar of the zone, whatever the hour of the day`() {
        listOf("Europe/Belgrade", "America/Los_Angeles", "Asia/Tokyo").forEach { id ->
            val zone = ZoneId.of(id)
            val evening = millis(zone, 2026, 11, 26, 23, 30)
            val earlyMorning = millis(zone, 2026, 11, 26, 0, 5)

            assertEquals(id, millis(zone, 2026, 11, 27, 8), ScheduleRules.tomorrowMorning(evening, zone))
            assertEquals(id, millis(zone, 2026, 11, 27, 8), ScheduleRules.tomorrowMorning(earlyMorning, zone))
        }
    }

    @Test
    fun `should keep eight o'clock across the change of clocks`() {
        val zone = ZoneId.of("Europe/Belgrade")

        // The night of 28 to 29 March 2026 loses an hour: tomorrow 08:00 is still 08:00 on the wall
        val at = ScheduleRules.tomorrowMorning(millis(zone, 2026, 3, 28, 22), zone)

        assertEquals(millis(zone, 2026, 3, 29, 8), at)
        assertEquals(8, java.time.Instant.ofEpochMilli(at).atZone(zone).hour)
    }
}
