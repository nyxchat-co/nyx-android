package com.nyx.nyxchat.domain.tor

import com.nyx.nyxchat.domain.push.repository.PushRegistrationRepository
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.usecase.ChooseInitialPrivacyLevelUseCase
import com.nyx.nyxchat.domain.wake.FakeStayConnectedRepository
import com.nyx.nyxchat.domain.wake.usecase.SetStayConnectedUseCase
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/** [ChooseInitialPrivacyLevelUseCase]: the first choice stores the level and runs what a move to that level runs. */
class ChooseInitialPrivacyLevelUseCaseTest {
    private val routes = FakeMediatorRouteRepository(chosen = false)
    private val push: PushRegistrationRepository = mock()
    private val stayConnected = FakeStayConnectedRepository()

    private fun useCase() = ChooseInitialPrivacyLevelUseCase(routes, push, SetStayConnectedUseCase(stayConnected))

    @Test
    fun `each level is stored as the first choice, with the push transport chosen and staying connected only at Maximum`() = runTest {
        PrivacyLevel.entries.forEach { level ->
            val routes = FakeMediatorRouteRepository(chosen = false)
            val push: PushRegistrationRepository = mock()
            val stayConnected = FakeStayConnectedRepository()

            assertTrue(ChooseInitialPrivacyLevelUseCase(routes, push, SetStayConnectedUseCase(stayConnected))(level))

            assertTrue(routes.isLevelChosen)
            assertEquals(level, routes.privacyLevel.value)
            verify(push).selectTransport()
            assertEquals("$level", if (level == PrivacyLevel.MAXIMUM) listOf(true) else emptyList<Boolean>(), stayConnected.calls)
        }
    }

    @Test
    fun `a choice that cannot be stored leaves the account unchosen and moves nothing`() = runTest {
        routes.firstChoiceFails = true

        assertFalse(useCase()(PrivacyLevel.STANDARD))

        assertFalse(routes.isLevelChosen)
        verify(push, never()).selectTransport()
        assertEquals(emptyList<Boolean>(), stayConnected.calls)
    }

    @Test
    fun `a push that cannot be moved does not undo the choice`() = runTest {
        whenever(push.selectTransport()).thenThrow(IllegalStateException("no file"))

        assertTrue(useCase()(PrivacyLevel.TOR))

        assertTrue(routes.isLevelChosen)
        assertEquals(PrivacyLevel.TOR, routes.privacyLevel.value)
    }

    @Test
    fun `setup takes Maximum when nothing was chosen and keeps a choice that was`() = runTest {
        assertTrue(useCase().ensureChosen())
        assertEquals(PrivacyLevel.MAXIMUM, routes.privacyLevel.value)
        assertTrue(routes.isLevelChosen)

        val chosen = FakeMediatorRouteRepository()
        assertTrue(ChooseInitialPrivacyLevelUseCase(chosen, push, SetStayConnectedUseCase(stayConnected)).ensureChosen())
        assertEquals(PrivacyLevel.STANDARD, chosen.privacyLevel.value)

        val broken = FakeMediatorRouteRepository(chosen = false).apply { firstChoiceFails = true }
        assertFalse(ChooseInitialPrivacyLevelUseCase(broken, push, SetStayConnectedUseCase(stayConnected)).ensureChosen())
    }
}
