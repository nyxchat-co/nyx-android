package com.nyx.nyxchat.ui.chat.schedule

import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.message.schedule.CancelScheduledMessageUseCase
import com.nyx.nyxchat.domain.message.schedule.EditScheduledMessageUseCase
import com.nyx.nyxchat.domain.message.schedule.FakeScheduledMessages
import com.nyx.nyxchat.domain.message.schedule.RecordingScheduledAlarm
import com.nyx.nyxchat.domain.message.schedule.RescheduleMessageUseCase
import com.nyx.nyxchat.domain.message.schedule.ScheduleClock
import com.nyx.nyxchat.domain.message.schedule.SendDueScheduledMessagesUseCase
import com.nyx.nyxchat.domain.message.schedule.SendScheduledNowUseCase
import com.nyx.nyxchat.domain.message.schedule.scheduledMessage
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

/** The sheets and the menu of a scheduled message on the chat screen. */
@OptIn(ExperimentalCoroutinesApi::class)
class ScheduledSendViewModelTest {

    @get:Rule
    val main = MainDispatcherRule(UnconfinedTestDispatcher())

    private val scheduled = FakeScheduledMessages(scheduledMessage("m", at = 90_000_000_000_000))
    private val clock = ScheduleClock { 1_000 }
    private val sendDue = SendDueScheduledMessagesUseCase({ true }, { scheduled }, RecordingScheduledAlarm(), clock)
    private val viewModel = ScheduledSendViewModel(
        RescheduleMessageUseCase(scheduled, clock),
        EditScheduledMessageUseCase(scheduled),
        SendScheduledNowUseCase(sendDue),
        CancelScheduledMessageUseCase(scheduled),
    )

    @Test
    fun `should open one sheet at a time and close it`() {
        viewModel.openMenu("m")
        assertEquals(ScheduleSheet.Menu("m"), viewModel.sheet.value)

        viewModel.openEditText("m")
        assertEquals(ScheduleSheet.EditText("m"), viewModel.sheet.value)

        viewModel.openChangeTime("m")
        assertEquals(ScheduleSheet.ChangeTime("m"), viewModel.sheet.value)

        viewModel.openDraftSheet()
        assertEquals(ScheduleSheet.Draft, viewModel.sheet.value)

        viewModel.dismiss()
        assertNull(viewModel.sheet.value)
    }

    @Test
    fun `should move the time, close the sheet and say nothing`() = runTest(UnconfinedTestDispatcher()) {
        val told = mutableListOf<Int>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.notices.collect { told += it } }
        viewModel.openChangeTime("m")

        viewModel.changeTime("m", 91_000_000_000_000)

        assertNull(viewModel.sheet.value)
        assertEquals(91_000_000_000_000, scheduled.rows.value.single().scheduledAt)
        assertEquals(emptyList<Int>(), told)
        collector.cancel()
    }

    @Test
    fun `should refuse a time that is not ahead and say so`() = runTest(UnconfinedTestDispatcher()) {
        val told = mutableListOf<Int>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.notices.collect { told += it } }

        viewModel.changeTime("m", 500)

        assertEquals(listOf(R.string.schedule_past_time), told)
        assertEquals(90_000_000_000_000, scheduled.rows.value.single().scheduledAt)
        collector.cancel()
    }

    @Test
    fun `should tell that a message was sent meanwhile instead of failing`() = runTest(UnconfinedTestDispatcher()) {
        val told = mutableListOf<Int>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.notices.collect { told += it } }
        scheduled.sendScheduled("m", 2_000)

        viewModel.delete("m")
        viewModel.saveText("m", "text", hasAttachments = false)

        assertEquals(listOf(R.string.schedule_error_gone, R.string.schedule_error_gone), told)
        collector.cancel()
    }

    @Test
    fun `should send now and delete`() = runTest(UnconfinedTestDispatcher()) {
        viewModel.sendNow("m")
        assertEquals(listOf("m"), scheduled.claims.map { it.first })

        scheduled.rows.value = listOf(scheduledMessage("n", at = 90_000_000_000_000))
        viewModel.delete("n")
        assertEquals(emptyList<Any>(), scheduled.rows.value.filter { it.id == "n" })
    }

    @Test
    fun `should refuse a caption on a view-once message and say so`() = runTest(UnconfinedTestDispatcher()) {
        val told = mutableListOf<Int>()
        val collector = launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.notices.collect { told += it } }

        viewModel.saveText("m", "a line", hasAttachments = true, viewOnce = true)

        assertEquals(listOf(R.string.schedule_error_not_scheduled), told)
        assertEquals("hello", scheduled.rows.value.single().content)
        collector.cancel()
    }

    @Test
    fun `should save an edited text`() = runTest(UnconfinedTestDispatcher()) {
        viewModel.saveText("m", "  better  ", hasAttachments = false)

        assertEquals("better", scheduled.rows.value.single().content)
    }
}
