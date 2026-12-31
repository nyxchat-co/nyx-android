package com.nyx.nyxchat.domain.whistle

import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ChatSpacingTest {

    @Test
    fun `there is no gap until a level is chosen, though the mode reads on`() = runTest {
        val unchosen = object : MaxAnonymityMode {
            override fun isOn() = true

            override val isLevelChosen = false
        }

        ChatSpacing(unchosen, MailboxHold.None).next()

        assertEquals(0L, currentTime)
    }
}
