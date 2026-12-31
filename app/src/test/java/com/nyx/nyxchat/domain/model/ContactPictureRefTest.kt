package com.nyx.nyxchat.domain.model

import org.junit.Assert.assertEquals
import org.junit.Test

class ContactPictureRefTest {

    private fun shown(type: ConversationType, localRev: Long?, theirs: Boolean) = Conversation(
        "c", "Ana", emptyList(), null, 0, false, 0, 0, type, ConversationStatus.ACTIVE, null,
        hasAvatar = theirs, avatarRev = 3, localPictureRev = localRev,
    ).avatarRef

    @Test
    fun `should show the user's picture for a contact over theirs, and never for a chat that is no contact`() {
        val mine = AvatarRef("c", 9, local = true)
        val theirs = AvatarRef("c", 3)
        // Type, revision of the user's picture, whether the chat holds theirs, what is shown
        val cases = listOf(
            listOf(ConversationType.DIRECT, 9L, true, mine),
            listOf(ConversationType.DIRECT, 9L, false, mine),
            listOf(ConversationType.DIRECT, null, true, theirs),
            listOf(ConversationType.DIRECT, null, false, null),
            listOf(ConversationType.GROUP, 9L, true, theirs),
            listOf(ConversationType.GROUP, 9L, false, null),
            listOf(ConversationType.WHISTLE, 9L, true, null),
            listOf(ConversationType.NOTE_TO_SELF, 9L, true, null),
        )

        for (case in cases) {
            assertEquals(case.toString(), case[3], shown(case[0] as ConversationType, case[1] as Long?, case[2] as Boolean))
        }
    }
}
