package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.TEST_PEER_BUNDLE
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify

@OptIn(ExperimentalCoroutinesApi::class)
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
            Triple(emptySet(), true, listOf("group")),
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

    @Test
    fun `a level raised during a pass ends it, so no mailbox follows another`() = runTest {
        var maximum = false
        val made = mutableListOf<String>()
        val devices: DeviceBook = mock {
            onBlocking { isMain() } doReturn false
            onBlocking { thisDeviceRoots() } doReturn emptySet()
        }
        val transport: LinkTransport = mock {
            onBlocking { mintDeviceDid(any()) } doAnswer { call ->
                made += call.arguments[0] as String
                // The person raises the level while the first DID is made
                maximum = true
                "did:peer:mine-${call.arguments[0]}"
            }
            onBlocking { mintBundle(any()) } doReturn TEST_PEER_BUNDLE
        }
        val mode = object : MaxAnonymityMode {
            override fun isOn() = maximum

            override val isLevelChosen = true
        }
        val roots = RootChats { listOf("c1", "c2", "c3").map { RootChat("did:peer:root-$it", it, emptyList()) } }

        assertEquals(1, DeviceMinter(roots, transport, devices, mock(), mode).mintAll())
        assertEquals(listOf("c1"), made)
    }

    @Test
    fun `a level raised while a join makes the rest of its DIDs ends that pass`() = runTest {
        val level = MutableStateFlow(PrivacyLevel.STANDARD)
        val made = mutableListOf<String>()
        val devices: DeviceBook = mock {
            onBlocking { thisDeviceRoots() } doSuspendableAnswer { made.map { "did:peer:root-$it" }.toSet() }
            onBlocking { ownDevices() } doReturn emptyList()
        }
        val transport: LinkTransport = mock {
            onBlocking { mintDeviceDid(any()) } doSuspendableAnswer {
                made += it.getArgument<String>(0)
                if (made.size == 2) level.value = PrivacyLevel.MAXIMUM
                "did:peer:mine-${made.last()}"
            }
            onBlocking { mintBundle(any()) } doReturn TEST_PEER_BUNDLE
        }
        val env: LinkEnvironment = mock { onBlocking { level() } doSuspendableAnswer { level.value } }
        val roots = RootChats { listOf("c1", "c2", "c3", "c4").map { RootChat("did:peer:root-$it", it, emptyList()) } }
        val confirmation = JoinConfirmation(env, devices, roots, DeviceMinter(roots, transport, devices, mock(), maximumMode { level.value == PrivacyLevel.MAXIMUM }), mock())

        confirmation.onNamed()
        assertTrue(confirmation.await(this))
        runCurrent()

        assertEquals(listOf("c1", "c2"), made)
    }
}
