package com.nyx.nyxchat.domain.notification

import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.notification.model.NotificationKind
import org.junit.Assert.assertEquals
import org.junit.Test

/** Which notification kind an arrival posts: a hidden conversation never says "whistle". */
class NotificationKindsTest {

    @Test
    fun `a whistle posts the whistle kind, and every other type the chat kind`() {
        assertEquals(NotificationKind.WHISTLE, notificationKindOf(ConversationType.WHISTLE, isHidden = false))
        assertEquals(NotificationKind.CHAT, notificationKindOf(ConversationType.DIRECT, isHidden = false))
        assertEquals(NotificationKind.CHAT, notificationKindOf(ConversationType.GROUP, isHidden = false))
        assertEquals(NotificationKind.CHAT, notificationKindOf(ConversationType.NOTE_TO_SELF, isHidden = false))
    }

    @Test
    fun `a hidden conversation posts the chat kind whatever its type`() {
        ConversationType.entries.forEach { type ->
            assertEquals("$type", NotificationKind.CHAT, notificationKindOf(type, isHidden = true))
        }
    }
}
