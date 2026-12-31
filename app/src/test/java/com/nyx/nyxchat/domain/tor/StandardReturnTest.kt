package com.nyx.nyxchat.domain.tor

import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import com.nyx.nyxchat.domain.devices.AccountDevice
import com.nyx.nyxchat.domain.devices.LinkedDevices
import com.nyx.nyxchat.domain.message.AppVisibility
import com.nyx.nyxchat.domain.push.repository.PushRegistrationRepository
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.usecase.ObserveStandardReturnUseCase
import com.nyx.nyxchat.domain.tor.usecase.PrivacyLevelResult
import com.nyx.nyxchat.domain.tor.usecase.ReturnFromStandardUseCase
import com.nyx.nyxchat.domain.tor.usecase.SetPrivacyLevelUseCase
import com.nyx.nyxchat.domain.tor.usecase.SwitchToStandardUseCase
import com.nyx.nyxchat.domain.wake.FakeStayConnectedRepository
import com.nyx.nyxchat.domain.wake.usecase.SetStayConnectedUseCase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.stub
import org.mockito.kotlin.whenever

/** The switch of the offer of Standard ([SwitchToStandardUseCase]), the way back in the chat list and its tap. */
@OptIn(ExperimentalCoroutinesApi::class)
class StandardReturnTest {

    private class Visibility : AppVisibility {
        var visible = true
        override fun isVisible() = visible
        override val starts = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        override val stops: Flow<Unit> get() = stopped
        val stopped = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    }

    private inner class Rig(scope: TestScope) {
        val routes = FakeMediatorRouteRepository().also { it.startAt(PrivacyLevel.TOR) }
        val tor = FakeTorRepository()
        val push: PushRegistrationRepository = mock()
        val session = MutableStateFlow(true)
        val visibility = Visibility()
        var usable = true
        var main = true
        var nowMs = 1_000_000L
        private val devices = object : LinkedDevices {
            override fun observe() = emptyFlow<List<AccountDevice>>()

            override suspend fun isMain() = main
        }
        val setLevel = SetPrivacyLevelUseCase(routes, push, SetStayConnectedUseCase(FakeStayConnectedRepository()), devices = { devices })
        private val check = SessionUsableCheck { usable }
        val row by lazy { ObserveStandardReturnUseCase(routes, tor, session, visibility, scope.backgroundScope) { nowMs } }
        val switch by lazy { SwitchToStandardUseCase(routes, setLevel, check, row) }
        val goBack by lazy { ReturnFromStandardUseCase(routes, setLevel, check, row) }

        fun background() {
            visibility.visible = false
            visibility.stopped.tryEmit(Unit)
        }

        fun foreground() {
            visibility.visible = true
            visibility.starts.tryEmit(Unit)
        }

        /** As a process that starts on Standard with the way back stored. */
        fun cameByTheOffer() {
            routes.startAt(PrivacyLevel.STANDARD)
            routes.remembered = PrivacyLevel.TOR
        }
    }

    private fun TestScope.rig() = Rig(this)

    /** What a change carries along takes a moment, as in the app: whoever follows the level runs meanwhile. */
    private fun Rig.slowPush(then: () -> Unit = {}) = push.stub {
        onBlocking { selectTransport() } doSuspendableAnswer {
            delay(10)
            then()
        }
    }

    @Test
    fun `the switch lowers to Standard as Settings does, and stores the way back with it`() = runTest {
        val rig = rig()

        assertEquals(PrivacyLevelResult.APPLIED, rig.switch())

        assertEquals(listOf(PrivacyLevel.STANDARD), rig.routes.calls)
        assertEquals(PrivacyLevel.TOR, rig.routes.remembered)
    }

    @Test
    fun `the switch changes nothing after a lock, at Maximum, on a linked device or when the change fails`() = runTest {
        data class Case(val name: String, val expected: PrivacyLevelResult?, val level: PrivacyLevel = PrivacyLevel.TOR, val arrange: Rig.() -> Unit)
        listOf(
            Case("a tap that lands after a lock", null) { usable = false },
            Case("Maximum", null, PrivacyLevel.MAXIMUM) {},
            Case("a linked device", PrivacyLevelResult.NOT_CHANGED) { main = false },
            Case("an unwritten lowering", PrivacyLevelResult.NOT_CHANGED) { routes.lowerFails = true },
        ).forEach { case ->
            val rig = rig()
            rig.routes.startAt(case.level)
            case.arrange(rig)

            assertEquals(case.name, case.expected, rig.switch())

            assertEquals(case.name, case.level, rig.routes.privacyLevel.value)
            assertNull(case.name, rig.routes.remembered)
        }
    }

    @Test
    fun `the tap on the row raises to Medium and forgets the way back`() = runTest {
        val rig = rig()
        rig.cameByTheOffer()

        assertEquals(PrivacyLevelResult.APPLIED, rig.goBack())

        assertEquals(PrivacyLevel.TOR, rig.routes.privacyLevel.value)
        assertNull(rig.routes.remembered)
    }

    @Test
    fun `the tap on the row does nothing after a lock or with nothing to go back to, and a failed raise keeps it`() = runTest {
        val rig = rig()
        rig.cameByTheOffer()
        rig.usable = false
        assertNull(rig.goBack())
        assertEquals(emptyList<PrivacyLevel>(), rig.routes.calls)

        rig.usable = true
        rig.routes.remembered = null
        assertNull(rig.goBack())
        assertEquals(emptyList<PrivacyLevel>(), rig.routes.calls)

        rig.cameByTheOffer()
        whenever(rig.push.selectTransport()).thenThrow(IllegalStateException("no file"))
        assertEquals(PrivacyLevelResult.FAILED, rig.goBack())
        assertEquals(PrivacyLevel.STANDARD, rig.routes.privacyLevel.value)
        assertEquals(PrivacyLevel.TOR, rig.routes.remembered)
    }

    @Test
    fun `the row shows at a cold start, after a network change and once a day, and goes with the background`() = runTest {
        val rig = rig()
        rig.cameByTheOffer()
        val showing = rig.row()
        fun expect(name: String, expected: Boolean, change: Rig.() -> Unit) {
            change(rig)
            runCurrent()
            assertEquals(name, expected, showing.value != null)
            // The chat list is on screen, and draws what it is offered
            rig.row.drawn()
            runCurrent()
        }

        expect("a cold start", true) {}
        expect("the background", false) { background() }
        expect("back a moment later", false) { foreground() }
        expect("another network while in front", true) { tor.networkChanges.tryEmit(Unit) }
        expect("the background again", false) { background() }
        expect("another network while away", false) { tor.networkChanges.tryEmit(Unit) }
        expect("back after it", true) { foreground() }
        expect("away", false) { background() }
        expect("back just under a day later", false) {
            nowMs += DAY_MS - 1
            foreground()
        }
        expect("away", false) { background() }
        expect("back a day after it last showed", true) {
            nowMs += 1
            foreground()
        }
        expect("a lock", false) { session.value = false }
        expect("the unlock", false) { session.value = true }
        expect("a raise", false) {
            routes.startAt(PrivacyLevel.TOR)
            tor.networkChanges.tryEmit(Unit)
        }
    }

    @Test
    fun `a row the chat list never drew does not count as shown`() = runTest {
        val rig = rig()
        rig.cameByTheOffer()
        val showing = rig.row()
        runCurrent()
        val first = showing.value
        assertTrue(first != null)

        repeat(3) {
            rig.background()
            runCurrent()
            rig.foreground()
            runCurrent()
            assertTrue("still to be seen", showing.value != null)
        }
        assertTrue("each offer is a new one to the list", showing.value != first)

        rig.row.drawn()
        rig.background()
        runCurrent()
        rig.foreground()
        runCurrent()
        assertNull(showing.value)
    }

    @Test
    fun `nothing is read before the PIN, and Standard chosen any other way has no row`() = runTest {
        val rig = rig()
        rig.session.value = false
        rig.cameByTheOffer()
        val showing = rig.row()
        runCurrent()
        rig.tor.networkChanges.tryEmit(Unit)
        rig.row.drawn()
        runCurrent()
        assertTrue("the level was taken in", rig.routes.levelFollowers > 0)
        assertNull(showing.value)
        assertEquals(0, rig.routes.returnReads)

        rig.routes.remembered = null
        rig.session.value = true
        runCurrent()
        assertNull(showing.value)
        assertTrue("read once the session opened", rig.routes.returnReads > 0)
        assertEquals(emptyList<PrivacyLevel>(), rig.routes.calls)
    }

    @Test
    fun `a raise that lands between the tap on the sheet and the change is not lowered again`() = runTest {
        val rig = rig()
        rig.slowPush()
        rig.routes.startAt(PrivacyLevel.STANDARD)
        // One change holds the lock at Medium, and a raise waits behind it
        launch { rig.setLevel.takeOver(PrivacyLevel.TOR) }
        launch { rig.setLevel.takeOver(PrivacyLevel.MAXIMUM) }
        runCurrent()

        assertNull(rig.switch())

        assertEquals(PrivacyLevel.MAXIMUM, rig.routes.privacyLevel.value)
    }

    @Test
    fun `a raise that lands between the tap on the row and the change is not lowered again`() = runTest {
        val rig = rig()
        rig.slowPush()
        rig.routes.startAt(PrivacyLevel.MAXIMUM)
        // A lowering holds the lock at Standard, and a raise waits behind it
        launch { rig.setLevel(PrivacyLevel.STANDARD) }
        launch { rig.setLevel.takeOver(PrivacyLevel.MAXIMUM) }
        runCurrent()
        rig.routes.remembered = PrivacyLevel.TOR

        assertNull(rig.goBack())

        assertEquals(PrivacyLevel.MAXIMUM, rig.routes.privacyLevel.value)
    }

    @Test
    fun `a way back that failed is still there to be tapped`() = runTest {
        val rig = rig()
        rig.cameByTheOffer()
        val showing = rig.row()
        runCurrent()
        rig.row.drawn()
        rig.slowPush { throw IllegalStateException("no file") }

        assertEquals(PrivacyLevelResult.FAILED, rig.goBack())
        runCurrent()

        assertTrue(showing.value != null)
    }

    @Test
    fun `the row is not there after the switch, not even for a moment, and comes a day later`() = runTest {
        val rig = rig()
        rig.slowPush()
        val showing = rig.row()
        val seen = mutableListOf<Int?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { showing.collect(seen::add) }
        val switch = rig.switch
        runCurrent()

        switch()
        runCurrent()

        assertEquals(listOf<Int?>(null), seen)
        assertEquals(PrivacyLevel.TOR, rig.routes.remembered)

        rig.background()
        runCurrent()
        rig.nowMs += DAY_MS
        rig.foreground()
        runCurrent()
        assertTrue(showing.value != null)
        assertEquals("shown is only offered", PrivacyLevel.STANDARD, rig.routes.privacyLevel.value)
    }

    private companion object {
        const val DAY_MS = 24 * 60 * 60_000L
    }
}
