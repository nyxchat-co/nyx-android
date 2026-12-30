package com.nyx.nyxchat.domain.tor

import com.nyx.nyxchat.domain.message.AppVisibility
import com.nyx.nyxchat.domain.model.NetworkStatus
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.tor.model.MainTorNotice
import com.nyx.nyxchat.domain.tor.model.MainTorNotice.BRIDGING
import com.nyx.nyxchat.domain.tor.model.MainTorNotice.CONNECTING
import com.nyx.nyxchat.domain.tor.model.MainTorNotice.QUIET
import com.nyx.nyxchat.domain.tor.model.MainTorNotice.STALLED
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.model.TorRouteState
import com.nyx.nyxchat.domain.tor.model.TorVia
import com.nyx.nyxchat.domain.tor.usecase.ObserveMainTorNoticeUseCase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/**
 * [ObserveMainTorNoticeUseCase]: what the chats say while all chats go through Tor and the connection
 * is not up, by the debt of the wait: nothing for 20 s (30 s until the first connection of a
 * session), connecting until 90 s, then stalled. The debt is paid back while connected, stands still
 * in the background, offline and while the dial is paused, and is forgotten on lock.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ObserveMainTorNoticeUseCaseTest {

    private class Visibility : AppVisibility {
        var visible = true
        override fun isVisible() = visible
        override val starts = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        override val stops: Flow<Unit> get() = stopped
        val stopped = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    }

    /** The inputs of the notice. It starts with the session open, Tor for all chats, a dial under way, a network and the app in front. */
    private class Rig {
        val routes = FakeMediatorRouteRepository().also { it.startAt(PrivacyLevel.TOR) }
        val session = MutableStateFlow(true)
        val connected = MutableStateFlow(false)
        val dialling = MutableStateFlow(true)
        val network = MutableStateFlow(NetworkStatus.CONNECTED)
        val torRoute = MutableStateFlow(TorRouteState())
        val visibility = Visibility()

        fun background() {
            visibility.visible = false
            visibility.stopped.tryEmit(Unit)
        }

        fun foreground() {
            visibility.visible = true
            visibility.starts.tryEmit(Unit)
        }

        fun connect() {
            connected.value = true
        }

        fun drop() {
            connected.value = false
        }
    }

    /** [change] happens, then [afterMs] pass, and the notice is [expected]. */
    private class Step(val afterMs: Long, val expected: MainTorNotice?, val change: Rig.() -> Unit = {})

    private fun TestScope.notice(rig: Rig): StateFlow<MainTorNotice?> {
        val connection: WebSocketRepository = mock()
        whenever(connection.isConnected).thenReturn(rig.connected as StateFlow<Boolean>)
        whenever(connection.isDialling).thenReturn(rig.dialling as StateFlow<Boolean>)
        val flow = ObserveMainTorNoticeUseCase(rig.routes, connection, rig.torRoute, rig.session, rig.network, rig.visibility, backgroundScope) { testScheduler.currentTime }()
        backgroundScope.launch { flow.collect {} }
        runCurrent()
        return flow
    }

    private val cases: Map<String, List<Step>> = mapOf(
        "the first connection of a session is quiet for 30 s, stalled at 90 s" to listOf(
            Step(29_999, QUIET),
            Step(1, CONNECTING),
            Step(59_999, CONNECTING),
            Step(1, STALLED),
            Step(600_000, STALLED),
        ),
        "a drop after it is quiet for 20 s" to listOf(
            Step(5_000, QUIET),
            Step(60_000, null) { connect() },
            Step(19_999, QUIET) { drop() },
            Step(1, CONNECTING),
        ),
        "drops close together add up, and the third one shows" to listOf(
            Step(0, QUIET),
            Step(0, null) { connect() },
            Step(10_000, QUIET) { drop() },
            Step(4_000, null) { connect() },
            Step(10_000, QUIET) { drop() },
            Step(4_000, null) { connect() },
            Step(7_999, QUIET) { drop() },
            Step(1, CONNECTING),
        ),
        "what a long outage left is paid back by being connected" to listOf(
            Step(600_000, STALLED),
            Step(60_000, null) { connect() },
            Step(0, CONNECTING) { drop() },
            Step(60_000, STALLED),
        ),
        "no more than 90 s of waiting is remembered" to listOf(
            Step(600_000, STALLED),
            Step(70_001, null) { connect() },
            Step(0, QUIET) { drop() },
            Step(1, CONNECTING),
        ),
        "a lock forgets the debt and the connection" to listOf(
            Step(0, null) { connect() },
            Step(120_000, STALLED) { drop() },
            Step(0, null) {
                session.value = false
                dialling.value = false
            },
            Step(29_999, QUIET) {
                session.value = true
                dialling.value = true
            },
            Step(1, CONNECTING),
        ),
        "a paused dial says nothing and keeps the debt as it was" to listOf(
            Step(15_000, QUIET),
            Step(600_000, null) { dialling.value = false },
            Step(14_999, QUIET) { dialling.value = true },
            Step(1, CONNECTING),
        ),
        "the background stops the debt, even with the dial still under way" to listOf(
            Step(25_000, QUIET),
            Step(600_000, QUIET) { background() },
            Step(4_999, QUIET) { foreground() },
            Step(1, CONNECTING),
        ),
        "being connected in the background pays nothing back" to listOf(
            Step(60_000, CONNECTING),
            Step(0, null) {
                background()
                connect()
            },
            Step(600_000, null),
            Step(0, null) { foreground() },
            Step(0, CONNECTING) { drop() },
            Step(30_000, STALLED),
        ),
        "no network stops the debt while it is still quiet" to listOf(
            Step(25_000, QUIET),
            Step(600_000, QUIET) { network.value = NetworkStatus.NO_CONNECTION },
            Step(4_999, QUIET) { network.value = NetworkStatus.POOR_CONNECTION },
            Step(1, CONNECTING),
        ),
        "no network stops the debt while it connects" to listOf(
            Step(40_000, CONNECTING),
            Step(600_000, CONNECTING) { network.value = NetworkStatus.NO_CONNECTION },
            Step(49_999, CONNECTING) { network.value = NetworkStatus.CONNECTED },
            Step(1, STALLED),
        ),
        "turning Tor off ends the notice and the debt" to listOf(
            Step(90_000, STALLED),
            Step(0, null) { routes.startAt(PrivacyLevel.STANDARD) },
            Step(29_999, QUIET) { routes.startAt(PrivacyLevel.TOR) },
            Step(1, CONNECTING),
        ),
        "a clearnet socket still up as Tor is turned on is not the first connection" to listOf(
            Step(0, null) {
                routes.startAt(PrivacyLevel.STANDARD)
                connect()
            },
            Step(0, null) { routes.startAt(PrivacyLevel.TOR) },
            Step(29_999, QUIET) { drop() },
            Step(1, CONNECTING),
        ),
        "on the clearnet there is nothing, however long" to listOf(
            Step(0, null) { routes.startAt(PrivacyLevel.STANDARD) },
            Step(600_000, null),
        ),
        "with nothing dialling there is nothing, however long" to listOf(
            Step(0, null) { dialling.value = false },
            Step(600_000, null),
        ),
        "a connection ends the notice at once" to listOf(
            Step(45_000, CONNECTING),
            Step(0, null) { connect() },
        ),
        "a bridge Nyx chose is named once the wait is worth a word" to listOf(
            Step(29_999, QUIET) { torRoute.value = TorRouteState(TorVia.SNOWFLAKE) },
            Step(1, BRIDGING),
            Step(60_000, STALLED),
        ),
        "a switch of route during the wait does not restart it" to listOf(
            Step(40_000, CONNECTING),
            Step(49_999, BRIDGING) { torRoute.value = TorRouteState(TorVia.SNOWFLAKE) },
            Step(1, STALLED),
        ),
    )

    @Test
    fun `the notice follows the debt of the wait`() {
        cases.forEach { (name, steps) ->
            runTest {
                val rig = Rig()
                val notice = notice(rig)
                steps.forEachIndexed { index, step ->
                    step.change(rig)
                    runCurrent()
                    advanceTimeBy(step.afterMs)
                    runCurrent()
                    assertEquals("$name, step $index", step.expected, notice.value)
                }
            }
        }
    }
}
