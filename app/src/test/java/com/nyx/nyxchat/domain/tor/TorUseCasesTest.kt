package com.nyx.nyxchat.domain.tor

import com.nyx.nyxchat.domain.tor.model.InvalidTorBridgesException
import com.nyx.nyxchat.domain.tor.model.TorBridgeConfig
import com.nyx.nyxchat.domain.tor.model.TorScreen
import com.nyx.nyxchat.domain.tor.usecase.ApplyTorBridgesUseCase
import com.nyx.nyxchat.domain.tor.usecase.ReleaseTorUseCase
import com.nyx.nyxchat.domain.tor.usecase.ResetTorUseCase
import com.nyx.nyxchat.domain.tor.usecase.StartTorUseCase
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Applying a bridge choice: the repository saves it and moves Tor to it. */
class TorUseCasesTest {

    private val repository = FakeTorRepository()
    private val screen = TorScreen()

    @Test
    fun `apply hands the choice to the repository`() = runTest {
        val config = TorBridgeConfig(webtunnelLines = "webtunnel 192.0.2.1:443")

        ApplyTorBridgesUseCase(repository)(config)

        assertEquals(config, repository.saved)
        assertEquals(listOf("apply"), repository.calls)
    }

    @Test
    fun `a choice that is refused saves nothing`() = runTest {
        val failure = runCatching { ApplyTorBridgesUseCase(repository)(TorBridgeConfig(webtunnelLines = "bad line")) }.exceptionOrNull()

        assertTrue(failure is InvalidTorBridgesException)
        assertEquals(TorBridgeConfig(), repository.saved)
    }

    @Test
    fun `start, release and reset go to the repository`() = runTest {
        StartTorUseCase(repository)(screen)
        ReleaseTorUseCase(repository)(screen)
        ResetTorUseCase(repository)()

        assertEquals(listOf("start", "release", "reset"), repository.calls)
    }
}
