package com.nyx.nyxchat.domain.tor

import com.nyx.nyxchat.data.devices.StoredMainDeviceLevel
import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.data.tor.FakeKeyValueStore
import com.nyx.nyxchat.domain.devices.AccountDevice
import com.nyx.nyxchat.domain.devices.LinkedDevices
import com.nyx.nyxchat.domain.push.repository.PushRegistrationRepository
import com.nyx.nyxchat.domain.sync.SentSync
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.usecase.PrivacyLevelResult
import com.nyx.nyxchat.domain.tor.usecase.SetPrivacyLevelUseCase
import com.nyx.nyxchat.domain.wake.FakeStayConnectedRepository
import com.nyx.nyxchat.domain.wake.usecase.SetStayConnectedUseCase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever

/**
 * [SetPrivacyLevelUseCase]: what each move between levels runs (the route, the push transport,
 * staying connected), and that a level whose side effect fails is put back.
 */
class SetPrivacyLevelUseCaseTest {

    private val routes = FakeMediatorRouteRepository()
    private val push: PushRegistrationRepository = mock()
    private val stayConnected = FakeStayConnectedRepository()

    private fun useCase() = SetPrivacyLevelUseCase(
        routes,
        push,
        SetStayConnectedUseCase(stayConnected),
        sync = { sync },
    )

    @Test
    fun `each move runs the route, the push transport choice and staying connected for the level it reaches`() = runTest {
        data class Move(val from: PrivacyLevel, val to: PrivacyLevel, val stayConnected: Boolean?)
        listOf(
            Move(PrivacyLevel.STANDARD, PrivacyLevel.TOR, stayConnected = null),
            Move(PrivacyLevel.STANDARD, PrivacyLevel.MAXIMUM, stayConnected = true),
            Move(PrivacyLevel.TOR, PrivacyLevel.MAXIMUM, stayConnected = true),
            Move(PrivacyLevel.MAXIMUM, PrivacyLevel.TOR, stayConnected = false),
            Move(PrivacyLevel.MAXIMUM, PrivacyLevel.STANDARD, stayConnected = false),
            Move(PrivacyLevel.TOR, PrivacyLevel.STANDARD, stayConnected = null),
        ).forEach { move ->
            org.mockito.kotlin.reset(push)
            routes.calls.clear()
            routes.startAt(move.from)
            stayConnected.calls.clear()

            val result = useCase()(move.to)

            assertEquals("$move", PrivacyLevelResult.APPLIED, result)
            assertEquals("$move", listOf(move.to), routes.calls)
            verify(push).selectTransport()
            assertEquals("$move", listOfNotNull(move.stayConnected), stayConnected.calls)
        }
    }

    private val preferences = UserPreferences(FakeKeyValueStore())
    private val mainLevel = StoredMainDeviceLevel(preferences)
    private val sync: SentSync = mock()

    private fun linkedUseCase() = SetPrivacyLevelUseCase(
        routes,
        push,
        SetStayConnectedUseCase(stayConnected),
        sync = { sync },
        devices = {
            object : LinkedDevices {
                override fun observe() = emptyFlow<List<AccountDevice>>()

                override suspend fun isMain() = false
            }
        },
        mainLevel = { mainLevel },
    )

    @Test
    fun `a linked device goes down to the level of its main device and no lower, and tells nobody`() = runTest {
        data class Case(val main: PrivacyLevel?, val to: PrivacyLevel, val expected: PrivacyLevelResult)
        listOf(
            Case(PrivacyLevel.STANDARD, PrivacyLevel.STANDARD, PrivacyLevelResult.APPLIED),
            Case(PrivacyLevel.STANDARD, PrivacyLevel.TOR, PrivacyLevelResult.APPLIED),
            Case(PrivacyLevel.TOR, PrivacyLevel.TOR, PrivacyLevelResult.APPLIED),
            Case(PrivacyLevel.TOR, PrivacyLevel.STANDARD, PrivacyLevelResult.BELOW_MAIN),
            Case(PrivacyLevel.MAXIMUM, PrivacyLevel.TOR, PrivacyLevelResult.BELOW_MAIN),
            Case(null, PrivacyLevel.TOR, PrivacyLevelResult.BELOW_MAIN),
        ).forEach { case ->
            val useCase = linkedUseCase()
            preferences.removeValue(StoredMainDeviceLevel.KEY)
            case.main?.let { mainLevel.remember(it, 1) }
            routes.startAt(PrivacyLevel.MAXIMUM)

            assertEquals("$case", case.expected, useCase(case.to))

            assertEquals("$case", if (case.expected == PrivacyLevelResult.APPLIED) case.to else PrivacyLevel.MAXIMUM, routes.privacyLevel.value)
        }
        verifyNoInteractions(sync)
    }

    @Test
    fun `after its own raise, and no answer of an older main device, a linked device stays up until a newer level is told`() = runTest {
        whenever(sync.settingsChanged(level = "maximum")).thenReturn(20L)
        routes.startAt(PrivacyLevel.TOR)
        mainLevel.remember(PrivacyLevel.TOR, 5)
        val useCase = linkedUseCase()

        assertEquals(PrivacyLevelResult.APPLIED, useCase(PrivacyLevel.MAXIMUM))
        // Said before the main device had the raise, and arriving after it
        mainLevel.remember(PrivacyLevel.TOR, 10)

        assertEquals(PrivacyLevelResult.BELOW_MAIN, useCase(PrivacyLevel.TOR))
        mainLevel.remember(PrivacyLevel.TOR, 21)
        assertEquals(PrivacyLevelResult.APPLIED, useCase(PrivacyLevel.TOR))
    }

    @Test
    fun `a takeover only raises, and telling sends the level in force`() = runTest {
        routes.startAt(PrivacyLevel.TOR)
        val useCase = linkedUseCase()

        assertEquals(PrivacyLevelResult.APPLIED, useCase.takeOver(PrivacyLevel.STANDARD))
        assertEquals(PrivacyLevel.TOR, routes.privacyLevel.value)
        useCase.tellInForce()

        verify(sync).levelByItself("tor")
        verifyNoMoreInteractions(sync)
    }

    @Test
    fun `at session open a linked device takes over a higher level of its main device, and nothing lower`() = runTest {
        data class Case(val told: PrivacyLevel?, val after: PrivacyLevel)
        listOf(
            Case(PrivacyLevel.MAXIMUM, PrivacyLevel.MAXIMUM),
            Case(PrivacyLevel.TOR, PrivacyLevel.TOR),
            Case(PrivacyLevel.STANDARD, PrivacyLevel.TOR),
            Case(null, PrivacyLevel.TOR),
        ).forEach { case ->
            preferences.removeValue(StoredMainDeviceLevel.KEY)
            case.told?.let { mainLevel.remember(it, 1) }
            routes.startAt(PrivacyLevel.TOR)

            linkedUseCase().settle()

            assertEquals("$case", case.after, routes.privacyLevel.value)
        }
        verifyNoInteractions(sync)
    }

    @Test
    fun `at session open a main device tells its level when the one last told is missing or another`() = runTest {
        for ((told, tells) in listOf(null to true, "standard" to true, "tor" to false)) {
            org.mockito.kotlin.reset(sync)
            whenever(sync.toldLevel()).thenReturn(told)
            routes.startAt(PrivacyLevel.TOR)

            useCase().settle()

            verify(sync, times(if (tells) 1 else 0)).levelByItself("tor")
            verify(sync, never()).settingsChanged(anyOrNull(), anyOrNull())
        }
    }

    private fun mainUseCase() = SetPrivacyLevelUseCase(
        routes,
        push,
        SetStayConnectedUseCase(stayConnected),
        sync = { sync },
        mainLevel = { mainLevel },
    )

    @Test
    fun `a raise that holds but is not stored counts as taken over only once it is stored`() = runTest {
        routes.raiseUnstored = true
        val useCase = useCase()

        assertEquals(PrivacyLevelResult.NOT_SAVED, useCase.takeOver(PrivacyLevel.TOR))
        // The frame runs again
        assertEquals(PrivacyLevelResult.NOT_SAVED, useCase.takeOver(PrivacyLevel.TOR))

        routes.raiseUnstored = false
        assertEquals(PrivacyLevelResult.APPLIED, useCase.takeOver(PrivacyLevel.TOR))
    }

    @Test
    fun `a main device keeps a level it could not take over and takes it as a session opens, unless the person chose since`() = runTest {
        whenever(push.selectTransport()).thenThrow(IllegalStateException("broken"))
        val useCase = mainUseCase()

        assertEquals(PrivacyLevelResult.FAILED, useCase.takeOver(PrivacyLevel.TOR))
        assertEquals(PrivacyLevel.TOR, StoredMainDeviceLevel(preferences).untaken)

        org.mockito.kotlin.reset(push)
        whenever(sync.toldLevel()).thenReturn("standard")
        useCase.settle()

        assertEquals(PrivacyLevel.TOR, routes.privacyLevel.value)
        assertEquals(null, mainLevel.untaken)
        verify(sync).levelByItself("tor")

        whenever(push.selectTransport()).thenThrow(IllegalStateException("broken"))
        assertEquals(PrivacyLevelResult.FAILED, useCase.takeOver(PrivacyLevel.MAXIMUM))
        org.mockito.kotlin.reset(push)
        assertEquals(PrivacyLevelResult.APPLIED, useCase(PrivacyLevel.STANDARD))
        useCase.settle()

        assertEquals(PrivacyLevel.STANDARD, routes.privacyLevel.value)
    }

    @Test
    fun `the person's choice on the main device lets a raise still owed go before it is carried along, and a tap that no longer stands keeps it`() = runTest {
        routes.startAt(PrivacyLevel.TOR)
        mainLevel.untaken = PrivacyLevel.MAXIMUM
        val useCase = mainUseCase()

        assertEquals(null, useCase.ifStill(PrivacyLevel.MAXIMUM, PrivacyLevel.STANDARD))
        assertEquals(PrivacyLevel.MAXIMUM, mainLevel.untaken)

        // The process may end here: what is still owed then is taken as the next session opens
        var owed: PrivacyLevel? = null
        whenever(push.selectTransport()).doSuspendableAnswer { owed = mainLevel.untaken }
        useCase(PrivacyLevel.STANDARD)

        assertEquals(null, owed)
    }

    @Test
    fun `a main device whose level is only a guess keeps the raise of a linked device`() = runTest {
        routes.startAt(PrivacyLevel.MAXIMUM)
        routes.isLevelGuessed = true

        assertEquals(PrivacyLevelResult.NOT_SAVED, mainUseCase().takeOver(PrivacyLevel.TOR))
        assertEquals(PrivacyLevel.TOR, mainLevel.untaken)
    }

    @Test
    fun `a level that could not be read is told to nobody`() = runTest {
        routes.isLevelGuessed = true

        useCase().settle()
        useCase().tellInForce()

        verify(sync, never()).levelByItself(any())
    }

    @Test
    fun `a raise is under way from before the ring dismiss is withdrawn until the level has moved, and a lowering never is`() = runTest {
        val seen = mutableListOf<String>()
        fun note(step: String) {
            seen += "$step at ${routes.privacyLevel.value}, under way ${routes.raiseUnderWay}"
        }
        whenever(push.withdrawRingDismiss()).doSuspendableAnswer { note("withdraw") }
        whenever(push.selectTransport()).doSuspendableAnswer { note("move") }
        routes.startAt(PrivacyLevel.STANDARD)

        useCase()(PrivacyLevel.TOR)

        assertEquals(listOf("withdraw at STANDARD, under way true", "move at TOR, under way true"), seen)
        assertFalse(routes.raiseUnderWay)
        seen.clear()
        useCase()(PrivacyLevel.STANDARD)
        assertEquals(listOf("move at STANDARD, under way false"), seen)
    }

    @Test
    fun `a raise that fails or is left is under way no longer`() = runTest {
        // Given - the push cannot be moved
        whenever(push.selectTransport()).thenThrow(IllegalStateException("no file"))
        routes.startAt(PrivacyLevel.STANDARD)

        assertEquals(PrivacyLevelResult.FAILED, useCase()(PrivacyLevel.TOR))
        assertFalse(routes.raiseUnderWay)

        // and - the screen is left while the withdrawal waits
        org.mockito.kotlin.reset(push)
        whenever(push.withdrawRingDismiss()).doSuspendableAnswer { CompletableDeferred<Unit>().await() }
        val change = launch { useCase()(PrivacyLevel.TOR) }
        runCurrent()
        assertTrue(routes.raiseUnderWay)
        change.cancel()
        runCurrent()

        assertFalse(routes.raiseUnderWay)
        assertEquals(PrivacyLevel.STANDARD, routes.privacyLevel.value)
    }

    @Test
    fun `a push that cannot be moved puts the level back`() = runTest {
        whenever(push.selectTransport()).thenThrow(IllegalStateException("no file"))
        routes.startAt(PrivacyLevel.TOR)

        val result = useCase()(PrivacyLevel.MAXIMUM)

        assertEquals(PrivacyLevelResult.FAILED, result)
        assertEquals(PrivacyLevel.TOR, routes.privacyLevel.value)
        assertEquals(listOf(PrivacyLevel.MAXIMUM, PrivacyLevel.TOR), routes.calls)
    }

    @Test
    fun `a move the route refuses runs nothing else`() = runTest {
        routes.startAt(PrivacyLevel.MAXIMUM)
        routes.lowerFails = true

        assertEquals(PrivacyLevelResult.NOT_CHANGED, useCase()(PrivacyLevel.STANDARD))

        verify(push, never()).selectTransport()
        assertEquals(PrivacyLevel.MAXIMUM, routes.privacyLevel.value)
    }

    @Test
    fun `a raise that could not be stored is in force and still carries the push along`() = runTest {
        routes.raiseUnstored = true

        assertEquals(PrivacyLevelResult.NOT_SAVED, useCase()(PrivacyLevel.MAXIMUM))

        verify(push).selectTransport()
        assertEquals(PrivacyLevel.MAXIMUM, routes.privacyLevel.value)
    }

    @Test
    fun `the same level again does nothing`() = runTest {
        routes.startAt(PrivacyLevel.TOR)

        assertEquals(PrivacyLevelResult.APPLIED, useCase()(PrivacyLevel.TOR))

        assertEquals(emptyList<PrivacyLevel>(), routes.calls)
    }

    @Test
    fun `two changes at once run one after the other, each from the level the one before left`() = runTest {
        val gate = CompletableDeferred<Unit>()
        whenever(push.selectTransport()).doSuspendableAnswer { gate.await() }
        val useCase = useCase()
        val results = mutableListOf<PrivacyLevelResult>()

        launch { results += useCase(PrivacyLevel.MAXIMUM) }
        launch { results += useCase(PrivacyLevel.TOR) }
        runCurrent()

        assertEquals("the second waits", listOf(PrivacyLevel.MAXIMUM), routes.calls)
        assertTrue(useCase.switching.first())

        gate.complete(Unit)
        runCurrent()

        assertEquals(listOf(PrivacyLevel.MAXIMUM, PrivacyLevel.TOR), routes.calls)
        assertEquals(PrivacyLevel.TOR, routes.privacyLevel.value)
        assertFalse(useCase.switching.first())
    }
}
