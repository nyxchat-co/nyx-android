package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.TEST_PEER_BUNDLE
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify

class DeviceMinterTest {

    @Test
    fun `nothing is sent behind a mint at Maximum, and below it is`() = runTest {
        for (maximum in listOf(true, false)) {
            val outbox: SyncQueue = mock()
            val devices: DeviceBook = mock { onBlocking { thisDeviceRoots() } doReturn emptySet() }
            val transport: LinkTransport = mock {
                onBlocking { mintDeviceDid("c1") } doReturn "did:peer:mine"
                onBlocking { mintBundle("did:peer:mine") } doReturn TEST_PEER_BUNDLE
            }
            val mode = object : MaxAnonymityMode {
                override fun isOn() = maximum

                override val isLevelChosen = true
            }

            DeviceMinter({ listOf(RootChat("did:peer:root", "c1", emptyList())) }, transport, devices, outbox, mode).mintAll()

            verify(outbox, times(if (maximum) 0 else 1)).flush()
        }
    }
}
