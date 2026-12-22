package com.nyx.nyxchat.domain.tor

import com.nyx.nyxchat.constants.AppConstants
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.tor.model.MainTorNotice
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.model.TorRouteState
import com.nyx.nyxchat.domain.tor.model.TorVia
import com.nyx.nyxchat.domain.tor.usecase.ObserveMainTorNoticeUseCase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/**
 * [ObserveMainTorNoticeUseCase]: what the chats say while all chats go through Tor and the connection
 * is not up. Connecting at first, stalled after 60 s of attempting, nothing on the clearnet, once
 * connected, or while no connection is being attempted (locked, background, no network).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ObserveMainTorNoticeUseCaseTest {

    private val routes = FakeMediatorRouteRepository()
    private val connected = MutableStateFlow(false)
    private val dialling = MutableStateFlow(true)
    private val torRoute = MutableStateFlow(TorRouteState())
    private val connection: WebSocketRepository = mock<WebSocketRepository>().also {
        whenever(it.isConnected).thenReturn(connected as StateFlow<Boolean>)
        whenever(it.isDialling).thenReturn(dialling as StateFlow<Boolean>)
    }

    private fun kotlinx.coroutines.test.TestScope.notice(): StateFlow<MainTorNotice?> {
        val flow = ObserveMainTorNoticeUseCase(routes, connection, torRoute, backgroundScope, stalledAfterMs = AppConstants.Mediator.ONION_STALLED_MS)()
        backgroundScope.launch { flow.collect {} }
        runCurrent()
        return flow
    }

    @Test
    fun `on the clearnet there is no notice, connected or not`() = runTest {
        val notice = notice()

        assertNull(notice.value)
        advanceTimeBy(10 * AppConstants.Mediator.ONION_STALLED_MS)
        assertNull(notice.value)
    }

    @Test
    fun `through Tor and not connected it says connecting, and after the long wait that it takes longer`() = runTest {
        routes.startAt(PrivacyLevel.TOR)
        val notice = notice()

        assertEquals(MainTorNotice.CONNECTING, notice.value)
        advanceTimeBy(AppConstants.Mediator.ONION_STALLED_MS - 1)
        assertEquals(MainTorNotice.CONNECTING, notice.value)
        advanceTimeBy(2)
        assertEquals(MainTorNotice.STALLED, notice.value)
        assertEquals("60 s, as the copy says", 60_000L, AppConstants.Mediator.ONION_STALLED_MS)
    }

    @Test
    fun `a connection that comes up ends the notice, and the next wait starts over`() = runTest {
        routes.startAt(PrivacyLevel.TOR)
        val notice = notice()
        advanceTimeBy(AppConstants.Mediator.ONION_STALLED_MS + 1)
        assertEquals(MainTorNotice.STALLED, notice.value)

        connected.value = true
        runCurrent()
        assertNull(notice.value)

        connected.value = false
        runCurrent()
        assertEquals("a new wait is young again", MainTorNotice.CONNECTING, notice.value)
    }

    @Test
    fun `turning Tor off ends the notice at once`() = runTest {
        routes.startAt(PrivacyLevel.TOR)
        val notice = notice()
        advanceTimeBy(AppConstants.Mediator.ONION_STALLED_MS + 1)

        routes.startAt(PrivacyLevel.STANDARD)
        runCurrent()

        assertNull(notice.value)
    }

    @Test
    fun `a connection that is down while nothing dials says nothing, however long`() = runTest {
        routes.startAt(PrivacyLevel.TOR)
        dialling.value = false
        val notice = notice()

        assertNull(notice.value)
        advanceTimeBy(10 * AppConstants.Mediator.ONION_STALLED_MS)
        assertNull(notice.value)
    }

    @Test
    fun `a connection down while locked for longer than the stall time reads connecting first once the dial starts`() = runTest {
        routes.startAt(PrivacyLevel.TOR)
        dialling.value = false
        val notice = notice()
        advanceTimeBy(5 * AppConstants.Mediator.ONION_STALLED_MS)
        assertNull(notice.value)

        dialling.value = true
        runCurrent()

        assertEquals(MainTorNotice.CONNECTING, notice.value)
        advanceTimeBy(AppConstants.Mediator.ONION_STALLED_MS - 1)
        assertEquals(MainTorNotice.CONNECTING, notice.value)
        advanceTimeBy(2)
        assertEquals(MainTorNotice.STALLED, notice.value)
    }

    @Test
    fun `a dial that pauses ends the notice, and the dial that follows begins a new wait`() = runTest {
        routes.startAt(PrivacyLevel.TOR)
        val notice = notice()
        advanceTimeBy(AppConstants.Mediator.ONION_STALLED_MS + 1)
        assertEquals(MainTorNotice.STALLED, notice.value)

        dialling.value = false
        runCurrent()
        assertNull(notice.value)

        dialling.value = true
        runCurrent()
        assertEquals(MainTorNotice.CONNECTING, notice.value)
    }

    @Test
    fun `while a bridge Nyx chose connects the notice is bridging, then stalled as always`() = runTest {
        routes.startAt(PrivacyLevel.TOR)
        torRoute.value = TorRouteState(TorVia.SNOWFLAKE)
        val notice = notice()

        assertEquals(MainTorNotice.BRIDGING, notice.value)
        advanceTimeBy(AppConstants.Mediator.ONION_STALLED_MS + 1)
        assertEquals(MainTorNotice.STALLED, notice.value)
    }

    @Test
    fun `a switch of route during the wait does not restart the stall clock`() = runTest {
        routes.startAt(PrivacyLevel.TOR)
        val notice = notice()
        advanceTimeBy(AppConstants.Mediator.ONION_STALLED_MS - 10_000)

        torRoute.value = TorRouteState(TorVia.SNOWFLAKE)
        runCurrent()
        assertEquals(MainTorNotice.BRIDGING, notice.value)
        advanceTimeBy(10_001)

        assertEquals(MainTorNotice.STALLED, notice.value)
    }
}
