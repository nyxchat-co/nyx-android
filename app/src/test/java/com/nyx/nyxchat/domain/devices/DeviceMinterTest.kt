package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.TEST_PEER_BUNDLE
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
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

    @Test
    fun `the first DID of a device is made in the chat with the fewest peers, at Maximum and after it in the most recent one`() = runTest {
        fun chat(id: String, peers: Int) = RootChat("root-$id", id, List(peers) { "peer-$it" })
        val chats = object : RootChats {
            override suspend fun all() = listOf(chat("group", 20), chat("left", 0), chat("recent", 1), chat("old", 1))

            override suspend fun isListed(root: String) = root != "root-left"
        }
        for ((done, maximum, order) in listOf(
            Triple(emptySet<String>(), false, listOf("recent", "group", "old", "left")),
            Triple(emptySet(), true, listOf("group", "recent", "old", "left")),
            Triple(setOf("root-recent"), false, listOf("group", "old", "left")),
        )) {
            val made = mutableListOf<String>()
            val transport: LinkTransport = mock {
                onBlocking { mintDeviceDid(any()) } doSuspendableAnswer { "did-${it.getArgument<String>(0)}".also { _ -> made += it.getArgument<String>(0) } }
                onBlocking { mintBundle(any()) } doReturn TEST_PEER_BUNDLE
            }
            val devices: DeviceBook = mock { onBlocking { thisDeviceRoots() } doReturn done }

            DeviceMinter(chats, transport, devices, mock(), maximumMode { maximum }).mintAll()

            assertEquals(order, made)
        }
    }
}
