package com.nyx.nyxchat.ui.inapp

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class InAppNotifierTest {

    private val notifier = InAppNotifier()

    @Test
    fun `a listening host receives what is shown`() = runTest {
        val received = mutableListOf<NyxNotice>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { notifier.notices.toList(received) }

        notifier.success(7)
        notifier.error(8, body = 9)

        assertEquals(listOf(NoticeTone.Success, NoticeTone.Error), received.map { it.tone })
        assertEquals(9, received[1].body?.res)
        job.cancel()
    }

    @Test
    fun `a notice raised before any host listens waits once`() {
        notifier.info(3)

        assertEquals(3, notifier.takeEarly()?.title?.res)
        assertNull(notifier.takeEarly())
    }

    @Test
    fun `only the latest notice waits for a host`() {
        notifier.info(3)
        notifier.info(4)

        assertEquals(4, notifier.takeEarly()?.title?.res)
    }

    @Test
    fun `a notice a listening host took leaves nothing waiting`() = runTest {
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { notifier.notices.toList(mutableListOf()) }

        notifier.success(5)

        assertNull(notifier.takeEarly())
        job.cancel()
    }
}
