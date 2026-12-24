package com.nyx.nyxchat.ui.inapp

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NoticeControllerTest {

    private fun notice(res: Int = 1, tone: NoticeTone = NoticeTone.Success, action: NoticeAction? = null) = NyxNotice(tone, NoticeText(res), action = action)

    private fun TestScope.after(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    @Test
    fun `a notice shows and goes after four seconds`() = runTest {
        val controller = NoticeController(backgroundScope)
        controller.post(notice())
        assertNotNull(controller.shown.value)

        after(NoticeController.NOTICE_MS - 1)
        assertNotNull(controller.shown.value)

        after(1)
        assertNull(controller.shown.value)
    }

    @Test
    fun `a notice with an action stays for six seconds`() = runTest {
        val controller = NoticeController(backgroundScope)
        controller.post(notice(action = NoticeAction(2) {}))

        after(NoticeController.NOTICE_MS)
        assertNotNull(controller.shown.value)

        after(NoticeController.NOTICE_WITH_ACTION_MS - NoticeController.NOTICE_MS)
        assertNull(controller.shown.value)
    }

    @Test
    fun `a notice that reads the same collapses into the one on screen and restarts its clock`() = runTest {
        val controller = NoticeController(backgroundScope)
        controller.post(notice())
        val first = controller.shown.value!!
        after(3_000)

        controller.post(notice())

        assertEquals(first.id, controller.shown.value!!.id)
        after(3_000)
        assertNotNull(controller.shown.value)
        after(1_000)
        assertNull(controller.shown.value)
    }

    @Test
    fun `a different notice replaces the one on screen`() = runTest {
        val controller = NoticeController(backgroundScope)
        controller.post(notice(res = 1))
        val first = controller.shown.value!!

        controller.post(notice(res = 2))

        assertEquals(2, controller.shown.value!!.notice.title.res)
        assertNotEquals(first.id, controller.shown.value!!.id)
    }

    @Test
    fun `the same words in another tone are another notice`() = runTest {
        val controller = NoticeController(backgroundScope)
        controller.post(notice(tone = NoticeTone.Success))
        controller.post(notice(tone = NoticeTone.Error))

        assertEquals(NoticeTone.Error, controller.shown.value!!.notice.tone)
        assertEquals(2L, controller.shown.value!!.id)
    }

    @Test
    fun `a touch holds the notice and the full time runs again after it`() = runTest {
        val controller = NoticeController(backgroundScope)
        controller.post(notice())
        after(3_000)

        controller.hold()
        after(60_000)
        assertNotNull(controller.shown.value)

        controller.release()
        after(NoticeController.NOTICE_MS - 1)
        assertNotNull(controller.shown.value)
        after(1)
        assertNull(controller.shown.value)
    }

    @Test
    fun `a swipe dismisses at once and a later notice shows normally`() = runTest {
        val controller = NoticeController(backgroundScope)
        controller.post(notice())
        controller.dismiss()
        assertNull(controller.shown.value)

        controller.post(notice())
        after(NoticeController.NOTICE_MS)
        assertNull(controller.shown.value)
    }

    @Test
    fun `a notice that returns is back when the one over it has gone`() = runTest {
        val unfinishedRestore = NyxNotice(NoticeTone.Error, NoticeText(1), onDismiss = {})
        val ring = NyxNotice(NoticeTone.Info, NoticeText(2), action = NoticeAction(3) {}, returns = true)
        for (returning in listOf(unfinishedRestore, ring)) {
            val controller = NoticeController(backgroundScope)
            controller.post(returning)
            controller.post(notice(res = 9))

            after(NoticeController.NOTICE_MS)
            assertSame(returning, controller.shown.value!!.notice)

            controller.dismiss()
            assertNull(controller.shown.value)
        }
    }

    @Test
    fun `a lock takes down the session's notices and leaves one that waits for the person`() = runTest {
        val locked = MutableStateFlow(false)
        val controller = NoticeController(backgroundScope, locked)
        runCurrent()
        val waiting = NyxNotice(NoticeTone.Error, NoticeText(1), onDismiss = {})
        controller.post(waiting)
        controller.post(notice(res = 2, action = NoticeAction(3) {}))

        locked.value = true
        runCurrent()

        assertSame(waiting, controller.shown.value!!.notice)
    }

    @Test
    fun `tone follows the name of a string for the screens that know only its id`() {
        assertEquals(NoticeTone.Error, noticeToneOf("attachment_error_not_available"))
        assertEquals(NoticeTone.Error, noticeToneOf("chat_link_no_app"))
        assertEquals(NoticeTone.Success, noticeToneOf("message_copied"))
        assertEquals(NoticeTone.Success, noticeToneOf("attachment_export_saved"))
        assertEquals(NoticeTone.Info, noticeToneOf("forward_started"))
    }
}
