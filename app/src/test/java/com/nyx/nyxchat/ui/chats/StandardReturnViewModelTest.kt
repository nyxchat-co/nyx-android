package com.nyx.nyxchat.ui.chats

import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.KeyGateClosedException
import com.nyx.nyxchat.domain.tor.usecase.ObserveStandardReturnUseCase
import com.nyx.nyxchat.domain.tor.usecase.PrivacyLevelResult
import com.nyx.nyxchat.domain.tor.usecase.ReturnFromStandardUseCase
import com.nyx.nyxchat.ui.inapp.InAppNotifier
import com.nyx.nyxchat.ui.inapp.NoticeText
import com.nyx.nyxchat.ui.inapp.NyxNotice
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.stub
import org.mockito.kotlin.times
import org.mockito.kotlin.verifyBlocking

/** What a tap on the way back does while one runs, and how a raise that fails ends. */
@OptIn(ExperimentalCoroutinesApi::class)
class StandardReturnViewModelTest {

    private val observe: ObserveStandardReturnUseCase = mock { on { invoke() } doReturn MutableStateFlow(1) }
    private val goBack: ReturnFromStandardUseCase = mock()
    private val notifier = InAppNotifier()

    @Test
    fun `a second tap while the raise runs does nothing, and a later one tries again`() = runTest {
        val ended = CompletableDeferred<PrivacyLevelResult>()
        goBack.stub { onBlocking { invoke() } doSuspendableAnswer { ended.await() } }
        val viewModel = StandardReturnViewModel(observe, goBack, notifier, backgroundScope)

        viewModel.onGoBack()
        viewModel.onGoBack()
        runCurrent()
        verifyBlocking(goBack, times(1)) { invoke() }

        ended.complete(PrivacyLevelResult.APPLIED)
        runCurrent()
        viewModel.onGoBack()
        runCurrent()
        verifyBlocking(goBack, times(2)) { invoke() }
    }

    @Test
    fun `a raise that throws says the level was not changed, and one a lock refused says nothing`() = runTest {
        var failure: Exception = IllegalStateException("no file")
        goBack.stub { onBlocking { invoke() } doSuspendableAnswer { throw failure } }
        val viewModel = StandardReturnViewModel(observe, goBack, notifier, backgroundScope)
        val notices = mutableListOf<NyxNotice>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { notifier.notices.collect(notices::add) }

        viewModel.onGoBack()
        runCurrent()

        assertEquals(listOf(NoticeText(R.string.tor_for_all_not_changed)), notices.map { it.title })
        assertTrue("the banner is above the login screen too", notices.single().isPastPinOnly)

        failure = KeyGateClosedException(KeyGate.Site.DATABASE_PASSPHRASE)
        viewModel.onGoBack()
        runCurrent()

        assertEquals(1, notices.size)
    }
}
