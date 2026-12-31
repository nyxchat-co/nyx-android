package com.nyx.nyxchat.data.sync

import com.nyx.nyxchat.data.call.CallRuntime
import com.nyx.nyxchat.data.local.database.dao.ConversationDao
import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.tor.FakeKeyValueStore
import com.nyx.nyxchat.data.tor.MediatorRouteStore
import com.nyx.nyxchat.domain.auth.SessionUsableCheck
import com.nyx.nyxchat.domain.call.CallEvent
import com.nyx.nyxchat.domain.call.CallHandledBody
import com.nyx.nyxchat.domain.call.CallHandledHow
import com.nyx.nyxchat.domain.call.model.CallId
import com.nyx.nyxchat.domain.call.model.CallPeer
import com.nyx.nyxchat.domain.gcall.GroupCallAnnouncer
import com.nyx.nyxchat.domain.gcall.GroupCallSeats
import com.nyx.nyxchat.domain.model.DidCommTypes
import com.nyx.nyxchat.domain.repository.GroupRepository
import com.nyx.nyxchat.domain.sync.SyncItem
import com.nyx.nyxchat.domain.tor.LevelChange
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.whistle.MailboxDids
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class OwnDeviceCallWordsTest {

    private companion object {
        const val CALL = "50000000-0000-4000-8000-000000000002"
        const val CHAT = "conv-bob"
        const val GROUP = "group-1"
        const val ROOT = "did:peer:us-with-bob"
        const val GROUP_ROOT = "did:peer:us-in-the-group"
        const val NOW = 1_800_000_000_000L
    }

    /** What is so on the device that tells or takes a word. */
    private class Device(
        var level: PrivacyLevel = PrivacyLevel.STANDARD,
        var chosen: Boolean = true,
        var switching: Boolean = false,
        var usable: Boolean = true,
        var mailboxes: Set<String> = emptySet(),
        var seat: (String) -> String? = { it },
        var devices: List<OwnDeviceEntity> = emptyList(),
    ) {
        val queued = mutableListOf<SyncItem.Sent>()
        val queuedFor = mutableListOf<String>()
        val applied = mutableListOf<Any>()

        private val outbox: SyncOutbox = mock {
            onBlocking { queue(any()) } doAnswer { queued += it.getArgument<SyncItem.Sent>(0) }
            onBlocking { queueFor(any(), any()) } doAnswer { queuedFor += it.getArgument<String>(0) }
        }
        private val dao: DeviceDao = mock { onBlocking { ownDevices() } doAnswer { devices } }
        private fun chat(id: String, type: String) = ConversationEntity(id = id, displayName = "n", participants = """[{"userId":"$ROOT","displayName":"n","role":"MEMBER","isCurrentUser":true},{"userId":"did:peer:bob","displayName":"n","role":"MEMBER","isCurrentUser":false}]""", timestamp = 0, type = type)
        private val conversations: ConversationDao = mock {
            onBlocking { getConversationById(CHAT) } doReturn chat(CHAT, "DIRECT")
            onBlocking { getConversationById(GROUP) } doReturn chat(GROUP, "GROUP")
        }
        private val groups: GroupRepository = mock { onBlocking { getOurGroupDid(GROUP) } doReturn GROUP_ROOT }
        private val seats: GroupCallSeats = mock { onBlocking { ours(any()) } doAnswer { seat(it.getArgument(0)) } }
        private val boxes: MailboxDids = mock { onBlocking { isMailboxOrUnknown(any()) } doAnswer { it.getArgument<String>(0) in mailboxes } }
        private val calls: CallRuntime = mock { onBlocking { handle(any()) } doAnswer { applied.add(it.getArgument<CallEvent>(0)) } }
        private val announcer = object : GroupCallAnnouncer {
            override suspend fun started(call: com.nyx.nyxchat.domain.gcall.GroupCall) = null

            override fun handledElsewhere(callId: String, how: CallHandledHow) {
                applied += callId to how
            }
        }

        fun words(): OwnDeviceCallWords {
            val routes = MediatorRouteStore(FakeKeyValueStore())
            if (chosen) routes.setLevel(level)
            val change: LevelChange = mock { on { isSwitching } doAnswer { switching } }
            return OwnDeviceCallWords({ outbox }, { dao }, { conversations }, { groups }, { seats }, { boxes }, routes, { change }, { SessionUsableCheck { usable } }, { calls }, { announcer }) { NOW }
        }
    }

    private val peer = CallPeer(conversationId = CHAT, ourDid = ROOT, peerDid = "did:peer:bob")

    @Test
    fun `a decline is queued as a sent item of its chat, only at Standard, unlocked, off every mailbox and while the ring can stand`() = runTest {
        class Case(val name: String, val told: Boolean, val ageMs: Long = 45_000, val set: Device.() -> Unit = {})
        val cases = listOf(
            Case("Standard", true),
            Case("older than a ring", false, ageMs = 45_001),
            Case("Tor", false) { level = PrivacyLevel.TOR },
            Case("Maximum", false) { level = PrivacyLevel.MAXIMUM },
            Case("no level chosen", false) { chosen = false },
            Case("a change of the level under way", false) { switching = true },
            Case("locked", false) { usable = false },
            Case("our DID of the chat is a mailbox", false) { mailboxes = setOf(ROOT) },
            Case("our own DID under it is one", false) {
                seat = { "did:peer:our-own" }
                mailboxes = setOf("did:peer:our-own")
            },
            Case("our own DID under it is not known", false) { seat = { null } },
        )

        for (case in cases) {
            val device = Device().apply(case.set)

            device.words().declined(peer, requireNotNull(CallId.parse(CALL)), case.ageMs)

            assertEquals(case.name, if (case.told) 1 else 0, device.queued.size)
        }
    }

    @Test
    fun `the items carry the word as both apps read it`() = runTest {
        val device = Device()

        device.words().declined(peer, requireNotNull(CallId.parse(CALL)), 0)
        device.words().group(GROUP, CALL, CallHandledHow.JOINED, 0)

        val expected = listOf(CHAT to CallHandledBody(null, CALL, CallHandledHow.DECLINED), GROUP to CallHandledBody(GROUP, CALL, CallHandledHow.JOINED))
        assertEquals(expected, device.queued.map { it.conv to CallHandledBody.parse(it.inner) })
        for (item in device.queued) {
            val inner = JSONObject(item.inner)
            assertEquals(setOf("id", "type", "body", "created_time"), inner.keys().asSequence().toSet())
            assertEquals(DidCommTypes.GCALL_HANDLED, inner.getString("type"))
            assertEquals(NOW, inner.getLong("created_time"))
        }
    }

    @Test
    fun `a word is applied to its chat, and the main device passes a linked one's on to its other linked devices`() = runTest {
        fun own(id: String, main: Boolean = false) = OwnDeviceEntity(id, "Laptop", "desktop", main = main, linkOurDid = "did:peer:l-$id", linkPeerDid = "did:peer:r-$id")
        fun word(conv: String, groupId: String?, how: CallHandledHow) = SyncItem.Sent(conv, JSONObject().put("body", CallHandledBody(groupId, CALL, how).encode()).toString())
        val declined = CallEvent.DeclinedElsewhere(requireNotNull(CallId.parse(CALL)), CHAT)
        class Case(val name: String, val item: SyncItem.Sent, val applied: List<Any>, val passed: List<String>, val from: OwnDeviceEntity = own("d1"), val level: PrivacyLevel = PrivacyLevel.STANDARD)
        val cases = listOf(
            Case("a decline from a linked device", word(CHAT, null, CallHandledHow.DECLINED), listOf(declined), listOf("d2")),
            Case("from the main device", word(CHAT, null, CallHandledHow.DECLINED), listOf(declined), emptyList(), from = own("m", main = true)),
            Case("at Tor", word(CHAT, null, CallHandledHow.DECLINED), listOf(declined), emptyList(), level = PrivacyLevel.TOR),
            Case("a group's", word(GROUP, GROUP, CallHandledHow.JOINED), listOf(CALL to CallHandledHow.JOINED), listOf("d2")),
            Case("an answer of a 1:1 call", word(CHAT, null, CallHandledHow.JOINED), emptyList(), listOf("d2")),
            Case("a chat we do not hold", word("conv-x", null, CallHandledHow.DECLINED), emptyList(), emptyList()),
            Case("a 1:1 word for a group", word(GROUP, null, CallHandledHow.DECLINED), emptyList(), emptyList()),
            Case("a group word for a direct chat", word(CHAT, CHAT, CallHandledHow.DECLINED), emptyList(), emptyList()),
            Case("a group word under another chat", word(CHAT, GROUP, CallHandledHow.DECLINED), emptyList(), emptyList()),
        )

        for (case in cases) {
            val device = Device(level = case.level, devices = listOf(own("m", main = true), own("d1"), own("d2")))

            device.words().take(case.from, case.item)

            assertEquals(case.name, case.applied, device.applied)
            assertEquals(case.name, case.passed, device.queuedFor)
        }
    }
}
