package com.nyx.nyxchat.domain.devices

import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.mock

class RootAccessTest {

    private fun access(canMintRoots: Boolean, deviceIsMain: Boolean): RootAccess {
        val devices = object : LinkedDevices {
            override fun observe() = emptyFlow<List<AccountDevice>>()

            override suspend fun isMain() = deviceIsMain
        }
        val capabilities = object : PlatformCapabilities {
            override val canMintRoots = canMintRoots
        }
        return RootAccess(devices, { mock() }, capabilities)
    }

    @Test
    fun `a linked desktop never mints a root, whichever role its book gives it`() = runTest {
        assertFalse(access(canMintRoots = false, deviceIsMain = false).isMain())
        assertFalse(access(canMintRoots = false, deviceIsMain = true).isMain())
    }

    @Test
    fun `a phone mints roots when it is the main device and asks the main device when it is not`() = runTest {
        assertTrue(access(canMintRoots = true, deviceIsMain = true).isMain())
        assertFalse(access(canMintRoots = true, deviceIsMain = false).isMain())
    }
}
