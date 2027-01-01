package com.nyx.nyxchat.ui.gcall

import android.app.Activity
import android.app.KeyguardManager
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.domain.gcall.GroupCallAnnouncer
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class GroupRingAnswerTest {

    @Test
    fun `an Answer on a locked phone holds while the unlock is asked for, and is taken back when that is given up`() {
        val keyguard: KeyguardManager = mock { on { isKeyguardLocked } doReturn true }
        val window: Activity = mock { on { getSystemService(KeyguardManager::class.java) } doReturn keyguard }
        val announcer: GroupCallAnnouncer = mock()
        val callback = argumentCaptor<KeyguardManager.KeyguardDismissCallback>()

        window.answerRing(announcer, "c") {}
        verify(keyguard).requestDismissKeyguard(eq(window), callback.capture())
        verify(announcer).answering("c")
        verify(announcer, never()).answerGivenUp(any())
        callback.firstValue.onDismissCancelled()

        verify(announcer).answerGivenUp("c")
    }
}
