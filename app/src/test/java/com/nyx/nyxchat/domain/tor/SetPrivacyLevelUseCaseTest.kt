package com.nyx.nyxchat.domain.tor

import com.nyx.nyxchat.domain.push.repository.PushRegistrationRepository
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.usecase.PrivacyLevelResult
import com.nyx.nyxchat.domain.tor.usecase.SetPrivacyLevelUseCase
import com.nyx.nyxchat.domain.wake.FakeStayConnectedRepository
import com.nyx.nyxchat.domain.wake.usecase.SetStayConnectedUseCase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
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

    @Test
    fun `a linked device takes a raise but cannot lower the level below the account's`() = runTest {
        val linked = object : com.nyx.nyxchat.domain.devices.LinkedDevices {
            override fun observe() = kotlinx.coroutines.flow.emptyFlow<List<com.nyx.nyxchat.domain.devices.AccountDevice>>()

            override suspend fun isMain() = false
        }
        val useCase = SetPrivacyLevelUseCase(routes, push, SetStayConnectedUseCase(stayConnected), devices = dagger.Lazy { linked })
        routes.startAt(PrivacyLevel.TOR)

        assertEquals(PrivacyLevelResult.NOT_CHANGED, useCase(PrivacyLevel.STANDARD))
        assertEquals(PrivacyLevel.TOR, routes.privacyLevel.value)
        assertEquals(PrivacyLevelResult.APPLIED, useCase(PrivacyLevel.MAXIMUM))
    }

    @Test
    fun `a raise withdraws the ring dismiss before the level moves and ends the withdrawal after, and a lowering does neither`() = runTest {
        val order = mutableListOf<String>()
        whenever(push.withdrawRingDismiss()).doSuspendableAnswer { order += "withdraw at ${routes.privacyLevel.value}" }
        whenever(push.endRingDismissWithdrawal()).thenAnswer { order.add("end at ${routes.privacyLevel.value}") }
        routes.startAt(PrivacyLevel.STANDARD)

        useCase()(PrivacyLevel.TOR)

        assertEquals(listOf("withdraw at STANDARD", "end at TOR"), order)
        order.clear()
        useCase()(PrivacyLevel.STANDARD)
        assertEquals(emptyList<String>(), order)
    }

    @Test
    fun `a raise that fails or is left ends the withdrawal too`() = runTest {
        // Given - the push cannot be moved
        whenever(push.selectTransport()).thenThrow(IllegalStateException("no file"))
        routes.startAt(PrivacyLevel.STANDARD)

        assertEquals(PrivacyLevelResult.FAILED, useCase()(PrivacyLevel.TOR))
        verify(push).endRingDismissWithdrawal()

        // and - the screen is left while the withdrawal waits
        org.mockito.kotlin.reset(push)
        whenever(push.withdrawRingDismiss()).doSuspendableAnswer { CompletableDeferred<Unit>().await() }
        val change = launch { useCase()(PrivacyLevel.TOR) }
        runCurrent()
        change.cancel()
        runCurrent()

        verify(push).endRingDismissWithdrawal()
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
