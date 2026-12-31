package com.nyx.nyxchat.ui.toroffer

import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.KeyGateClosedException
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.model.StandardOffer
import com.nyx.nyxchat.domain.tor.usecase.ObserveStandardOfferUseCase
import com.nyx.nyxchat.domain.tor.usecase.PrivacyLevelResult
import com.nyx.nyxchat.domain.tor.usecase.SwitchToStandardUseCase
import com.nyx.nyxchat.ui.inapp.InAppNotifier
import com.nyx.nyxchat.ui.inapp.NoticeText
import com.nyx.nyxchat.ui.inapp.NyxNotice
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.stub
import org.mockito.kotlin.times
import org.mockito.kotlin.verifyBlocking

/** What a tap on "Switch to Standard" does with the sheet, and how a switch that fails ends. */
@OptIn(ExperimentalCoroutinesApi::class)
class StandardOfferViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule(UnconfinedTestDispatcher())

    private val offered = StandardOffer(PrivacyLevel.TOR, linked = false)
    private val observe: ObserveStandardOfferUseCase = mock { on { invoke() } doReturn MutableStateFlow(offered) }
    private val switch: SwitchToStandardUseCase = mock()
    private val notifier = InAppNotifier()
    private val notices = mutableListOf<NyxNotice>()

    private fun TestScope.viewModel() = StandardOfferViewModel(observe, switch, mock(), notifier, backgroundScope).also {
        backgroundScope.launch { it.offer.collect {} }
        backgroundScope.launch { notifier.notices.collect(notices::add) }
        runCurrent()
    }

    @Test
    fun `while a switch runs the sheet is gone and a second tap does nothing`() = runTest(mainDispatcherRule.testDispatcher) {
        val ended = CompletableDeferred<PrivacyLevelResult>()
        switch.stub { onBlocking { invoke() } doSuspendableAnswer { ended.await() } }
        val viewModel = viewModel()

        viewModel.onSwitchToStandard()
        viewModel.onSwitchToStandard()
        runCurrent()

        assertNull(viewModel.offer.value)
        verifyBlocking(switch, times(1)) { invoke() }

        // The source still offers: the sheet comes back once the switch has ended
        ended.complete(PrivacyLevelResult.NOT_CHANGED)
        runCurrent()
        assertEquals(offered, viewModel.offer.value)
    }

    @Test
    fun `a switch that throws says the level was not changed, past the PIN only, and one a lock refused says nothing`() = runTest(mainDispatcherRule.testDispatcher) {
        var failure: Exception = IllegalStateException("no file")
        switch.stub { onBlocking { invoke() } doSuspendableAnswer { throw failure } }
        val viewModel = viewModel()

        viewModel.onSwitchToStandard()
        runCurrent()

        assertEquals(listOf(NoticeText(R.string.tor_for_all_not_changed)), notices.map { it.title })
        assertTrue("the banner is above the login screen too", notices.single().isPastPinOnly)
        assertEquals("the sheet is not stuck", offered, viewModel.offer.value)

        failure = KeyGateClosedException(KeyGate.Site.DATABASE_PASSPHRASE)
        viewModel.onSwitchToStandard()
        runCurrent()

        assertEquals(1, notices.size)
    }
}
