package com.nyx.nyxchat.domain.devices

import com.nyx.nyxchat.TEST_PEER_BUNDLE
import com.nyx.nyxchat.domain.sync.SyncItem
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.whistle.MailboxDids
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class DeviceMinterTest {

    @Test
    fun `nothing is sent behind a mint at Maximum, and below it is`() = runTest {
        for (maximum in listOf(true, false)) {
            val outbox: SyncQueue = mock()
            val devices: DeviceBook = mock {
                onBlocking { thisDeviceRoots() } doReturn emptySet()
                // The write runs what goes with it, as the book does
                onBlocking { putThisDevice(any(), any(), anyOrNull(), any()) } doSuspendableAnswer { call -> call.getArgument<suspend () -> Unit>(3).invoke() }
            }
            val transport: LinkTransport = mock {
                onBlocking { mintDeviceDid("c1") } doReturn "did:peer:mine"
                onBlocking { mintBundle("did:peer:mine") } doReturn TEST_PEER_BUNDLE
            }
            val mode = object : MaxAnonymityMode {
                override fun isOn() = maximum

                override val isLevelChosen = true
            }

            DeviceMinter({ listOf(RootChat("did:peer:root", "c1", emptyList(), isNew = true)) }, transport, devices, outbox, mode, FakeCloser()).mintAll()

            verify(outbox, times(if (maximum) 0 else 1)).flush()
            verify(devices).forgetNew("c1")
        }
    }

    @Test
    fun `each DID is reported with its closing, and one whose closing could not be signed is not reported`() = runTest {
        val reported = mutableListOf<DeviceKeys>()
        val outbox: SyncQueue = mock {
            onBlocking { queueQuiet(any()) } doAnswer { call -> reported += checkNotNull(LinkItems.parseDeviceKeys(call.getArgument<SyncItem>(0) as SyncItem.Other)) }
        }
        val recorded = mutableListOf<String>()
        val devices: DeviceBook = mock {
            onBlocking { thisDeviceRoots() } doReturn emptySet()
            onBlocking { putThisDevice(any(), any(), anyOrNull(), any()) } doSuspendableAnswer { call ->
                recorded += call.getArgument<String>(0)
                call.getArgument<suspend () -> Unit>(3).invoke()
            }
        }
        val transport: LinkTransport = mock {
            onBlocking { mintDeviceDid(any()) } doAnswer { call -> "did:peer:mine-${call.arguments[0]}" }
            onBlocking { mintBundle(any()) } doReturn TEST_PEER_BUNDLE
        }
        val roots = RootChats { listOf("signed", "unsigned").map { RootChat("did:peer:root-$it", it, emptyList()) } }

        DeviceMinter(roots, transport, devices, outbox, maximumMode { false }, FakeCloser(unsigned = setOf("did:peer:mine-unsigned"))).mintAll()

        assertEquals(listOf("did:peer:mine-signed"), recorded)
        assertEquals("did:peer:mine-signed", FakeCloser().owner(checkNotNull(reported.single().close)))
    }

    @Test
    fun `a chat asked for is reported with the closing of its DID, and one that could not be signed gets none`() = runTest {
        for (signed in listOf(true, false)) {
            val reported = mutableListOf<DeviceKeys>()
            val outbox: SyncQueue = mock {
                onBlocking { releaseReports(any()) } doReturn false
                onBlocking { queueQuiet(any()) } doAnswer { call -> reported += checkNotNull(LinkItems.parseDeviceKeys(call.getArgument<SyncItem>(0) as SyncItem.Other)) }
            }
            val devices: DeviceBook = mock {
                onBlocking { isMain() } doReturn false
                onBlocking { isNamedHere(any()) } doReturn false
                onBlocking { putThisDevice(any(), any(), anyOrNull(), any()) } doSuspendableAnswer { call -> call.getArgument<suspend () -> Unit>(3).invoke() }
            }
            val transport: LinkTransport = mock {
                onBlocking { mintDeviceDid(any()) } doReturn "did:peer:mine"
                onBlocking { mintBundle(any()) } doReturn TEST_PEER_BUNDLE
            }
            val closer = FakeCloser(unsigned = if (signed) emptySet() else setOf("did:peer:mine"))
            val minter = DeviceMinter({ listOf(RootChat("did:peer:root", "c1", emptyList())) }, transport, devices, outbox, maximumMode { false }, closer)

            assertEquals(signed, minter.ask("c1") {})
            assertEquals(if (signed) listOf("did:peer:mine") else emptyList(), reported.map { FakeCloser().owner(checkNotNull(it.close)) })
        }
    }

    @Test
    fun `at Maximum only a chat made after the link gets a mailbox by itself, below it every chat does`() = runTest {
        // level chosen and Maximum, level not stored yet, below Maximum
        for ((maximum, chosen, expected) in listOf(Triple(true, true, listOf("new")), Triple(true, false, listOf("new")), Triple(false, true, listOf("old", "new")))) {
            val made = mutableListOf<String>()
            val devices: DeviceBook = mock {
                onBlocking { isMain() } doReturn false
                onBlocking { thisDeviceRoots() } doReturn emptySet()
            }
            val transport: LinkTransport = mock {
                onBlocking { mintDeviceDid(any()) } doAnswer { call -> "did:peer:mine-${call.arguments[0]}".also { made += call.arguments[0] as String } }
                onBlocking { mintBundle(any()) } doReturn TEST_PEER_BUNDLE
            }
            val mode = object : MaxAnonymityMode {
                override fun isOn() = maximum

                override val isLevelChosen = chosen
            }
            val roots = RootChats { listOf(RootChat("did:peer:root-old", "old", emptyList()), RootChat("did:peer:root-new", "new", emptyList(), isNew = true)) }
            val minter = DeviceMinter(roots, transport, devices, mock(), mode, FakeCloser())

            assertEquals("maximum=$maximum chosen=$chosen", expected.size, minter.pending())
            assertEquals("maximum=$maximum chosen=$chosen", expected.size, minter.mintAll())
            assertEquals("maximum=$maximum chosen=$chosen", expected, made)
        }
    }

    @Test
    fun `a new mailbox waits from before anything can name it and its report says it is one, and at Maximum no other DID is reported`() = runTest {
        // What the DID is decides, not what the level says once it is made
        for ((maximum, mailbox) in listOf(true to true, false to true, true to false, false to false)) {
            val order = mutableListOf<String>()
            val devices: DeviceBook = mock {
                onBlocking { isMain() } doReturn false
                onBlocking { thisDeviceRoots() } doReturn emptySet()
                onBlocking { putThisDevice(any(), any(), anyOrNull(), any()) } doSuspendableAnswer { call -> call.getArgument<suspend () -> Unit>(3).invoke() }
                onBlocking { holdNewMailbox(any()) } doAnswer { order += "waits" }
            }
            val transport: LinkTransport = mock {
                onBlocking { mintDeviceDid(any()) } doReturn "did:peer:mine"
                onBlocking { mintBundle(any()) } doReturn TEST_PEER_BUNDLE
            }
            val outbox: SyncQueue = mock {
                onBlocking { queueQuiet(any()) } doAnswer { call ->
                    val report = LinkItems.parseDeviceKeys(call.arguments[0] as SyncItem.Other)
                    order += if (report?.mailbox == true) "named a mailbox" else "named"
                }
            }
            val mode = object : MaxAnonymityMode {
                override fun isOn() = maximum

                override val isLevelChosen = true
            }

            val dids: MailboxDids = mock { onBlocking { isMailbox("did:peer:mine") } doReturn mailbox }

            DeviceMinter({ listOf(RootChat("did:peer:root", "c1", emptyList(), isNew = true)) }, transport, devices, outbox, mode, FakeCloser(), mailboxes = dagger.Lazy { dids }).mintAll()

            val expected = when {
                mailbox -> listOf("waits", "named a mailbox")
                maximum -> emptyList()
                else -> listOf("named")
            }
            assertEquals("maximum=$maximum mailbox=$mailbox", expected, order)
        }
    }

    @Test
    fun `a chat the person asks for is reported with no first hours, and the report leaves at once`() = runTest {
        data class Case(val name: String, val did: String?, val isQueued: Boolean, val isNamed: Boolean, val steps: List<String>)
        val cases = listOf(
            Case("no DID yet", null, false, false, listOf("mint", "release", "kept", "waits", "report", "release", "noted", "send")),
            Case("its report waits", "did:peer:mine", true, false, listOf("release", "noted", "send")),
            Case("reported and not answered", "did:peer:mine", false, false, listOf("release", "kept", "waits", "report", "release", "noted", "send")),
            Case("named by a list", "did:peer:mine", false, true, listOf("noted")),
            Case("a DID that is no mailbox, made below Maximum", "did:peer:plain", false, false, listOf("drop", "mint", "release", "kept", "waits", "report", "release", "noted", "send")),
        )
        for (case in cases) {
            val steps = mutableListOf<String>()
            val devices: DeviceBook = mock {
                onBlocking { isMain() } doReturn false
                onBlocking { thisDeviceDid("did:peer:root-c2") } doReturn case.did
                onBlocking { isNamedHere(any()) } doReturn case.isNamed
                onBlocking { putThisDevice(any(), any(), anyOrNull(), any()) } doSuspendableAnswer { call ->
                    steps += "kept"
                    call.getArgument<suspend () -> Unit>(3).invoke()
                }
                onBlocking { holdNewMailbox(any()) } doAnswer { steps += "waits" }
                onBlocking { dropThisDevice("did:peer:plain") } doAnswer { steps += "drop" }
            }
            val transport: LinkTransport = mock {
                onBlocking { mintDeviceDid(any()) } doAnswer { call -> "did:peer:mine".also { steps += "mint".takeIf { call.arguments[0] == "c2" } ?: "another chat" } }
                onBlocking { mintBundle("did:peer:mine") } doReturn TEST_PEER_BUNDLE
            }
            val outbox: SyncQueue = mock {
                onBlocking { releaseReports("did:peer:mine") } doAnswer { case.isQueued.also { steps += "release" } }
                onBlocking { queueQuiet(any()) } doAnswer { steps += "report" }
                onBlocking { sendAsked() } doAnswer { steps += "send" }
            }
            val mailbox: MailboxDids = mock { onBlocking { isMailbox(any()) } doAnswer { it.arguments[0] != "did:peer:plain" } }
            val roots = RootChats { listOf("c1", "c2").map { RootChat("did:peer:root-$it", it, emptyList()) } }
            val minter = DeviceMinter(roots, transport, devices, outbox, maximumMode { true }, FakeCloser(), mailboxes = dagger.Lazy { mailbox })

            assertTrue(case.name, minter.ask("c2") { steps += "noted" })

            assertEquals(case.name, case.steps, steps)
        }
    }

    @Test
    fun `a linked device closes the mailboxes no row names, and the main device none`() = runTest {
        for (main in listOf(true, false)) {
            val devices: DeviceBook = mock {
                onBlocking { isMain() } doReturn main
                onBlocking { unnamedMailboxes() } doReturn listOf("did:peer:left")
            }
            val transport: LinkTransport = mock()

            DeviceMinter({ emptyList() }, transport, devices, mock(), mock(), FakeCloser()).closeUnnamed()

            verify(transport, times(if (main) 0 else 1)).discardDeviceDid("did:peer:left")
        }
    }

    @Test
    fun `new DIDs are advertised once kept, the first at once and the rest after the pass, and a mailbox never is`() = runTest {
        val atOnce = DeviceMinter.CALLABLE_AT_ONCE
        class Case(val name: String, val limit: Int = DeviceMinter.MAX_PER_PASS, val mailbox: Boolean = false, val lockedAfter: Int = Int.MAX_VALUE, val rest: List<String>)
        val cases = listOf(
            Case("whole pass", rest = listOf("kept 41", "kept 42", "advertised [41, 42]")),
            Case("cut short by the lock", lockedAfter = atOnce + 1, rest = listOf("kept 41", "advertised [41]")),
            Case("stopped at its limit", limit = atOnce + 1, rest = listOf("kept 41")),
            Case("mailboxes", mailbox = true, rest = listOf("kept 41", "kept 42")),
        )
        for (case in cases) {
            val order = mutableListOf<String>()
            var made = 0
            var kept = 0
            val devices: DeviceBook = mock {
                onBlocking { isMain() } doReturn false
                onBlocking { thisDeviceRoots() } doReturn emptySet()
                onBlocking { putThisDevice(any(), any(), anyOrNull(), any()) } doSuspendableAnswer { call ->
                    if (kept == case.lockedAfter) throw CancellationException("locked")
                    call.getArgument<suspend () -> Unit>(3).invoke()
                    kept++
                    order += "kept ${call.getArgument<String>(0)}"
                }
            }
            val transport: LinkTransport = mock {
                onBlocking { mintDeviceDid(any()) } doSuspendableAnswer { "${++made}" }
                onBlocking { mintBundle(any()) } doReturn TEST_PEER_BUNDLE
                on { deviceDidsKept(any()) } doAnswer { call -> order += "advertised ${call.getArgument<List<String>>(0)}" }
            }
            val mode = object : MaxAnonymityMode {
                override fun isOn() = false

                override val isLevelChosen = true
            }
            val dids: MailboxDids = mock { onBlocking { isMailbox(any()) } doReturn case.mailbox }
            val chats = (1..atOnce + 2).map { RootChat("did:peer:root$it", "c$it", emptyList()) }

            runCatching { DeviceMinter({ chats }, transport, devices, mock(), mode, FakeCloser(), mailboxes = dagger.Lazy { dids }).mintAll(case.limit) }

            val first = (1..atOnce).flatMap { if (case.mailbox) listOf("kept $it") else listOf("kept $it", "advertised [$it]") }
            assertEquals(case.name, first + case.rest, order)
        }
    }

    @Test
    fun `at Maximum a device whose link pair is no mailbox makes none`() = runTest {
        for ((maximum, mailbox, expected) in listOf(Triple(true, true, 1), Triple(true, false, 0), Triple(false, false, 1))) {
            val devices: DeviceBook = mock {
                onBlocking { isMain() } doReturn false
                onBlocking { thisDeviceRoots() } doReturn emptySet()
            }
            val transport: LinkTransport = mock {
                onBlocking { mintDeviceDid(any()) } doReturn "did:peer:mine"
                onBlocking { mintBundle(any()) } doReturn TEST_PEER_BUNDLE
            }
            val mode = object : MaxAnonymityMode {
                override fun isOn() = maximum

                override val isLevelChosen = true
            }
            val pair: MainPair = mock { onBlocking { isMailbox() } doReturn mailbox }
            val minter = DeviceMinter({ listOf(RootChat("did:peer:root", "c1", emptyList(), isNew = true)) }, transport, devices, mock(), mode, FakeCloser(), dagger.Lazy { pair })

            assertEquals("maximum=$maximum mailbox=$mailbox", expected, minter.pending())
            assertEquals("maximum=$maximum mailbox=$mailbox", expected, minter.mintAll())
        }
    }

    @Test
    fun `the first DID of a device is made in the chat with the fewest peers, at Maximum and after it in the most recent one`() = runTest {
        fun chat(id: String, peers: Int, isNew: Boolean = false) = RootChat("root-$id", id, List(peers) { "peer-$it" }, isNew = isNew)
        val chats = object : RootChats {
            override suspend fun all() = listOf(chat("group", 20, isNew = true), chat("left", 0), chat("recent", 1, isNew = true), chat("old", 1))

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

            DeviceMinter(chats, transport, devices, mock(), maximumMode { maximum }, FakeCloser()).mintAll()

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
        val roots = RootChats { listOf("c1", "c2", "c3").map { RootChat("did:peer:root-$it", it, emptyList(), isNew = true) } }

        assertEquals(1, DeviceMinter(roots, transport, devices, mock(), mode, FakeCloser()).mintAll())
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
        val confirmation = JoinConfirmation(env, devices, roots, DeviceMinter(roots, transport, devices, mock(), maximumMode { level.value == PrivacyLevel.MAXIMUM }, FakeCloser()), mock())

        confirmation.onNamed()
        assertTrue(confirmation.await(this))
        runCurrent()

        assertEquals(listOf("c1", "c2"), made)
    }
}
