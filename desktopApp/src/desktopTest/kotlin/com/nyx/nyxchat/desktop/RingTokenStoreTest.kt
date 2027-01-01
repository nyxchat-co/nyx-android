package com.nyx.nyxchat.desktop

import com.nyx.nyxchat.data.devices.NaviaRingTokenStore
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.desktop.designexport.World
import com.nyx.nyxchat.desktop.designexport.findDependency
import com.nyx.nyxchat.desktop.designexport.viewModel
import com.nyx.nyxchat.ui.chats.ChatsViewModel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertNull

/** The store runs on the real Navia, which refuses a storage key that a mock takes: a DID is none. */
class RingTokenStoreTest {

    private val world = World("ring-tokens")

    @Before
    fun setUp() = world.open()

    @After
    fun tearDown() = world.close()

    @Test
    fun `a linked device keeps the ring token of a contact's device, and a later one replaces it`() = runBlocking {
        val navia = checkNotNull(findDependency(world.component.viewModel(ChatsViewModel::class.java), NaviaManager::class.java))
        val store = NaviaRingTokenStore(navia)
        val callee = navia.generateDid("https://mediator.example")
        val other = navia.generateDid("https://mediator.example")
        val first = navia.callTokenIfOpen(other, callee)
        val second = navia.callTokenIfOpen(callee, other)

        store.put(callee, first)
        assertContentEquals(first, store.get(callee))
        store.put(callee, second)
        assertContentEquals(second, store.get(callee))

        assertNull(runCatching { store.get(other) }.getOrNull())
    }
}
