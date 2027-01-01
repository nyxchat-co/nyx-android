package com.nyx.nyxchat.data.devices

import androidx.room.Room
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.DeviceEntity
import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.local.database.mapper.ConversationMapper
import com.nyx.nyxchat.domain.devices.LinkItems
import com.nyx.nyxchat.domain.devices.RingToken
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.sync.SentSync
import com.nyx.nyxchat.domain.sync.SyncItem
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Executor

/** A new contact on the main device: the linked devices are given the ring tokens of its devices (protocol 7.7, `ring`). */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class NewContactRingsTest {

    private companion object {
        const val OUR = "did:peer:our-root"
        const val PEER = "did:peer:peer-root"
        const val PEER_DEVICE = "did:peer:peer-device"
    }

    private lateinit var database: TestAppDatabase
    private lateinit var rings: NewContactRingsImpl
    private val queued = mutableListOf<SyncItem>()
    private var deriveFails = false

    @Before
    fun setUp() = runTest {
        val direct = Executor { it.run() }
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(direct)
            .setTransactionExecutor(direct)
            .build()
        val chat = Conversation(
            "c1", null,
            listOf(Participant(OUR, "me", null, ParticipantRole.MEMBER, 0L, true), Participant(PEER, "them", null, ParticipantRole.MEMBER, 0L, false)),
            null, 0, false, 0L, 0L, ConversationType.DIRECT, ConversationStatus.ACTIVE, null,
        )
        database.conversationDao().insertConversation(ConversationMapper.toEntity(chat))
        database.deviceDao().putDevice(DeviceEntity(PEER_DEVICE, PEER, ByteArray(32)))
        val directory = DeviceDirectory(database.deviceDao())
        val tokens = RingTokens(
            object : RingTokenStore {
                override suspend fun get(callee: String): ByteArray? = null

                override suspend fun put(callee: String, token: ByteArray) = Unit
            },
            directory,
            { root, callee ->
                check(!deriveFails)
                "$root>$callee".toByteArray().copyOf(RingToken.BYTES)
            },
            { _, item -> queued += item },
            { _, _ -> },
        )
        rings = NewContactRingsImpl(database.conversationDao(), database.deviceDao(), directory, { tokens }, { SentSync.None })
    }

    @After
    fun tearDown() {
        database.close()
    }

    private suspend fun withLinkedDevice() = database.deviceDao().putOwnDevice(OwnDeviceEntity("d1", "Tablet", "android", main = false, linkOurDid = "did:peer:l1", linkPeerDid = "did:peer:l2"))

    private fun callees() = queued.map { LinkItems.parseRing(it as SyncItem.Other)!!.callee }

    @Test
    fun `the main device gives its linked devices the ring token of every device of a new contact`() = runTest {
        withLinkedDevice()

        rings.contactActive("c1")

        assertEquals(listOf(PEER, PEER_DEVICE), callees())
    }

    @Test
    fun `an account of one device derives and queues nothing`() = runTest {
        rings.contactActive("c1")

        assertTrue(queued.isEmpty())
    }

    @Test
    fun `a linked device gives nothing, it holds no root key`() = runTest {
        database.deviceDao().putOwnDevice(OwnDeviceEntity("d-main", "Phone", "android", main = true, linkOurDid = "did:peer:l3", linkPeerDid = "did:peer:l4"))

        rings.contactActive("c1")

        assertTrue(queued.isEmpty())
    }

    @Test
    fun `a token that cannot be derived does not stop the contact from being made`() = runTest {
        withLinkedDevice()
        deriveFails = true

        rings.contactActive("c1")

        assertTrue(queued.isEmpty())
    }
}
