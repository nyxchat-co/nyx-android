package com.nyx.nyxchat.ui.chats

import com.nyx.nyxchat.domain.rebind.RebindProgress
import com.nyx.nyxchat.domain.rebind.RebindProgressSource
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import com.nyx.nyxchat.domain.tor.usecase.GetRebindProgressUseCase
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** The strip above the chat list shows the move of the chats, onto mailboxes at Maximum and back below it, until every chat has moved. */
@OptIn(ExperimentalCoroutinesApi::class)
class ChatMoveBannerViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(UnconfinedTestDispatcher())

    private fun shown(on: Boolean, chosen: Boolean = true, progress: RebindProgress, fails: Boolean = false): RebindProgress? {
        val viewModel = ChatMoveBannerViewModel(
            GetRebindProgressUseCase(
                object : RebindProgressSource {
                    override suspend fun progress(): RebindProgress = if (fails) error("unreadable") else progress
                },
            ),
            object : MaxAnonymityMode {
                override fun isOn() = on
                override val isLevelChosen = chosen
            },
        )
        var result: RebindProgress? = null
        runTest {
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { viewModel.progress.collect {} }
            result = viewModel.progress.value
        }
        return result
    }

    @Test
    fun `should show the count while chats are left to move at Maximum`() {
        assertEquals(RebindProgress(0, 2), shown(on = true, progress = RebindProgress(0, 2)))
        assertEquals(RebindProgress(1, 3, waiting = 1), shown(on = true, progress = RebindProgress(1, 3, waiting = 1)))
    }

    @Test
    fun `should show the back counts below Maximum while chats are still on a mailbox`() {
        assertEquals(RebindProgress(1, 3, back = true), shown(on = false, progress = RebindProgress(1, 3, back = true)))
    }

    @Test
    fun `should show nothing when every chat moved, there is none, or no level is chosen`() {
        assertEquals(null, shown(on = true, progress = RebindProgress(2, 2)))
        assertEquals(null, shown(on = true, progress = RebindProgress(0, 0)))
        assertEquals(null, shown(on = false, progress = RebindProgress(2, 2, back = true)))
        assertEquals(null, shown(on = true, chosen = false, progress = RebindProgress(0, 2)))
        assertEquals(null, shown(on = true, progress = RebindProgress(0, 2), fails = true))
    }

    @Test
    fun `should leave the chats whose contact did not follow out of the count, and end with the others`() {
        assertEquals(RebindProgress(2, 4), shown(on = true, progress = RebindProgress(2, 5, quiet = 1)))
        assertEquals(null, shown(on = true, progress = RebindProgress(4, 5, quiet = 1)))
        assertEquals(null, shown(on = false, progress = RebindProgress(4, 5, back = true, quiet = 1)))
    }

    @Test
    fun `should wait for the contacts when every chat left to move waits for its contact`() {
        assertEquals(true, RebindProgress(1, 3, waiting = 2).onlyWaiting)
        assertEquals(false, RebindProgress(1, 3, waiting = 1).onlyWaiting)
        assertEquals(false, RebindProgress(0, 2).onlyWaiting)
    }
}
