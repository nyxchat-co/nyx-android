package com.nyx.nyxchat.domain.pay

import com.nyx.nyxchat.domain.sync.SyncItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class PayEngineDevicesTest {
    private val epoch = "2026-12"

    private class Devices(var main: Boolean = true, val linked: List<String> = emptyList(), private val own: Map<String, String> = emptyMap(), private val noDid: Set<String> = emptySet()) : PayDevices {
        val sent = mutableMapOf<String, MutableList<SyncItem.Other>>()

        override suspend fun isMain() = main

        override suspend fun linked() = linked

        override suspend fun ourDid(root: String) = if (root in noDid) null else own[root] ?: root

        override suspend fun send(deviceId: String, take: suspend () -> List<SyncItem.Other>) {
            sent.getOrPut(deviceId) { mutableListOf() } += take()
        }

        fun tokensTo(deviceId: String) = sent[deviceId].orEmpty().mapNotNull { TokenItems.parse(it.json) }.sumOf { it.tokens.size }
    }

    @Test
    fun `the main device gives a linked device the tokens it needs and keeps the rest`() = runTest {
        val wallet = MemoryWallet().apply { give(epoch, 200) }
        val devices = Devices(linked = listOf("phone"))

        engineOf(wallet = wallet, devices = devices).giveToDevices()

        assertEquals(TokenShares.MIN_NEED, devices.tokensTo("phone"))
        assertEquals(200 - TokenShares.MIN_NEED, wallet.freshCount(epoch))
    }

    @Test
    fun `when the batch is short each device gets the same part of its need`() {
        listOf(1024, 4096).forEach { pool ->
            val targets = TokenShares.targets(pool, mainNeed = 3000, needs = mapOf("a" to 3000, "b" to 3000))
            assertEquals("pool $pool", pool / 3, targets.getValue("a"))
            assertEquals("pool $pool", pool / 3, targets.getValue("b"))
        }
    }

    @Test
    fun `a second pass gives only what the device is still owed`() = runTest {
        val wallet = MemoryWallet().apply { give(epoch, 200) }
        val devices = Devices(linked = listOf("phone"))
        val engine = engineOf(wallet = wallet, devices = devices)

        engine.giveToDevices()
        engine.giveToDevices()

        assertEquals(TokenShares.MIN_NEED, devices.tokensTo("phone"))
    }

    @Test
    fun `a lapsed subscription gives linked devices nothing`() = runTest {
        val wallet = MemoryWallet().apply { give(epoch, 200) }
        val devices = Devices(linked = listOf("phone"))

        engineOf(wallet = wallet, state = MemoryState(lapsed = true), devices = devices).giveToDevices()

        assertTrue(devices.sent.isEmpty())
        assertEquals(200, wallet.freshCount(epoch))
    }

    @Test
    fun `a linked device gives nothing and issues nothing`() = runTest {
        val wallet = MemoryWallet().apply { give(epoch, 200) }
        val devices = Devices(main = false, linked = listOf("phone"))
        val issuer = ScriptedIssuer(IssueReply.Signed(ByteArray(1)))

        val engine = engineOf(wallet = MemoryWallet(), issuer = issuer, devices = devices)
        engine.ensureIssued()
        engine.giveToDevices()

        assertTrue(issuer.requests.isEmpty())
        assertTrue(devices.sent.isEmpty())
    }

    @Test
    fun `a linked device puts the tokens it is given into its wallet and funds with them`() = runTest {
        val wallet = MemoryWallet()
        val funds = ScriptedFunds()
        val engine = engineOf(wallet = wallet, funds = funds, devices = Devices(main = false))
        val given = TokenItems.items(epoch, List(3) { byteArrayOf(9, it.toByte()) }).map { TokenItems.parse(it.json)!! }

        given.forEach { engine.take(it) }
        val result = engine.fund(listOf("did:device-bob"), MarkKind.IN, ownDid = null, group = false)

        assertEquals(setOf("did:device-bob"), result.funded)
        assertEquals(2, wallet.freshCount(epoch))
    }

    @Test
    fun `tokens given twice or for a month that is not wanted are not kept`() = runTest {
        val wallet = MemoryWallet()
        val engine = engineOf(wallet = wallet, devices = Devices(main = false))
        val given = GivenTokens(epoch, listOf(byteArrayOf(1), byteArrayOf(2)))

        engine.take(given)
        engine.take(given)
        engine.take(GivenTokens("2025-01", listOf(byteArrayOf(3))))

        assertEquals(2, wallet.tokenCount(epoch))
        assertEquals(0, wallet.tokenCount("2025-01"))
    }

    @Test
    fun `tokens that arrive refresh the status, and tokens that are refused do not`() = runTest {
        var refreshed = 0
        val engine = engineOf(devices = Devices(main = false), tokensChanged = { refreshed++ })

        engine.take(GivenTokens(epoch, listOf(byteArrayOf(1))))
        engine.take(GivenTokens("2025-01", listOf(byteArrayOf(2))))

        assertEquals(1, refreshed)
    }

    @Test
    fun `the main device does not take tokens`() = runTest {
        val wallet = MemoryWallet()

        engineOf(wallet = wallet, devices = Devices(main = true)).take(GivenTokens(epoch, listOf(byteArrayOf(1))))

        assertEquals(0, wallet.tokenCount(epoch))
    }

    @Test
    fun `a tokens item splits by size and anything not exactly its shape is dropped`() {
        val items = TokenItems.items(epoch, List(TokenItems.PER_ITEM + 1) { byteArrayOf(it.toByte(), 1) })
        assertEquals(listOf(TokenItems.PER_ITEM, 1), items.map { TokenItems.parse(it.json)!!.tokens.size })
        assertNotNull(TokenItems.parse(items.first().json))

        listOf(
            """{"t":"tokens","epoch":"2026-13","tokens":["AQ"]}""",
            """{"t":"tokens","epoch":"2026-12","tokens":[]}""",
            """{"t":"tokens","epoch":"2026-12","tokens":["not base64!"]}""",
            """{"t":"tokens","epoch":"2026-12"}""",
            "not json",
        ).forEach { assertNull(it, TokenItems.parse(it)) }
    }

    @Test
    fun `a linked device marks the DID its chats write to when it is given tokens, and never the root's`() = runTest {
        val funds = ScriptedFunds()
        val devices = Devices(main = false, own = mapOf("root" to "device"))
        var now = MID_DECEMBER
        val engine = engineOf(
            wallet = MemoryWallet(),
            funds = funds,
            devices = devices,
            clock = { now },
            pauses = Pauses(onPause = { now += it }),
            chats = { listOf(ActiveChat("device", emptyList())) },
            background = CoroutineScope(Dispatchers.Unconfined),
        )

        engine.take(GivenTokens(epoch, List(64) { byteArrayOf(it.toByte()) }))
        assertEquals(listOf("device"), funds.frames.flatten().map { it.did })

        engine.fund(listOf("bob"), MarkKind.RING, ownDid = "root", group = false)
        assertEquals(listOf("device", "bob", "device"), funds.frames.flatten().map { it.did })
    }

    @Test
    fun `no mark is paid for a root this device has no DID under, and a new mailbox of ours is marked`() = runTest {
        val funds = ScriptedFunds(mailboxes = setOf("mailbox"))
        val engine = engineOf(wallet = MemoryWallet().apply { give(epoch, 8) }, funds = funds, devices = Devices(main = false, noDid = setOf("root", "mailbox")))

        engine.fund(listOf("bob"), MarkKind.IN, ownDid = "root", group = false)
        engine.fund(emptyList(), MarkKind.IN, ownDid = "mailbox", group = false)

        assertEquals(listOf("bob", "mailbox"), funds.frames.flatten().map { it.did })
    }
}
