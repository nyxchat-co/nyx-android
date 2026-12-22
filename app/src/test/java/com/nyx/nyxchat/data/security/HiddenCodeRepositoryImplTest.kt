package com.nyx.nyxchat.data.security

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.transaction.DatabaseTransactionRunner
import com.nyx.nyxchat.domain.hidden.HiddenCodePolicy
import com.nyx.nyxchat.domain.hidden.HiddenCodeTagger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * The secret code over a real Room database and a stand-in tagger with the same shape as the
 * vault's (an HMAC over salt and code under a key): a right code reveals, a wrong one answers
 * exactly as a search that matches nothing, a missing code and a missing key cost the same single
 * tag, guesses are budgeted, and the code is never stored.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class HiddenCodeRepositoryImplTest {

    private lateinit var database: TestAppDatabase
    private lateinit var repository: HiddenCodeRepositoryImpl
    private val tagger = CountingTagger()

    private val transaction = object : DatabaseTransactionRunner {
        override suspend fun <R> invoke(block: suspend () -> R): R = block()
    }

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            TestAppDatabase::class.java,
        ).allowMainThreadQueries().build()
        repository = newRepository()
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun newRepository() = HiddenCodeRepositoryImpl(
        hiddenCodeDao = database.hiddenCodeDao(),
        conversationDao = database.conversationDao(),
        tagger = tagger,
        transaction = transaction,
        ioDispatcher = Dispatchers.Unconfined,
    )

    @Test
    fun `the right code matches, a wrong one does not`() = runTest {
        repository.setCode("4821", emptyList())

        assertTrue(repository.matches("4821"))
        assertFalse(repository.matches("4822"))
        assertFalse(repository.matches("482"))
        assertFalse(repository.matches("kafa"))
        assertFalse(repository.matches(""))
    }

    @Test
    fun `with no code set nothing matches, and a candidate costs one tag as it does with a code set`() = runTest {
        tagger.calls = 0
        assertFalse(repository.matches("4821"))
        assertFalse(repository.matches("pozdrav"))
        val withoutCode = tagger.calls

        repository.setCode("4821", emptyList())
        tagger.calls = 0
        assertFalse(repository.matches("1234"))
        assertFalse(repository.matches("pozdrav"))

        assertEquals("one tag per candidate, set or not", withoutCode, tagger.calls)
        assertEquals(2, tagger.calls)
    }

    @Test
    fun `while the keys are not held nothing matches, even the right code`() = runTest {
        repository.setCode("4821", emptyList())

        tagger.keysHeld = false

        assertFalse(repository.matches("4821"))
    }

    @Test
    fun `isSet says whether a code is stored`() = runTest {
        assertFalse(repository.isSet())

        repository.setCode("4821", emptyList())

        assertTrue(repository.isSet())
    }

    @Test
    fun `a code of the wrong shape is refused and stores nothing`() = runTest {
        listOf("", "123", "123456789", "12ab", "12 34", "١٢٣٤").forEach { bad ->
            val failure = runCatching { repository.setCode(bad, emptyList()) }.exceptionOrNull()
            assertTrue("\"$bad\" is refused", failure is IllegalArgumentException)
        }
        assertFalse(repository.isSet())
    }

    @Test
    fun `the code is never stored, and the same code gets a new salt and tag every time`() = runTest {
        repository.setCode("4821", emptyList())
        val first = database.hiddenCodeDao().get()!!
        repository.setCode("4821", emptyList())
        val second = database.hiddenCodeDao().get()!!

        assertFalse("the digits are not in the row", String(first.salt + first.tag, Charsets.ISO_8859_1).contains("4821"))
        assertFalse(first.salt.contentEquals(second.salt))
        assertFalse(first.tag.contentEquals(second.tag))
        assertTrue(repository.matches("4821"))
    }

    @Test
    fun `a new code replaces the old one`() = runTest {
        repository.setCode("4821", emptyList())

        repository.setCode("90210", emptyList())

        assertFalse(repository.matches("4821"))
        assertTrue(repository.matches("90210"))
    }

    @Test
    fun `setting the code hides the given conversations in the same step, and only those`() = runTest {
        insert("a")
        insert("b")
        insert("c")

        repository.setCode("4821", listOf("a", "b"))

        assertTrue(database.conversationDao().getConversationById("a")!!.isHidden)
        assertTrue(database.conversationDao().getConversationById("b")!!.isHidden)
        assertFalse(database.conversationDao().getConversationById("c")!!.isHidden)
    }

    @Test
    fun `removing the code clears it and brings every hidden chat back`() = runTest {
        insert("a")
        insert("b")
        repository.setCode("4821", listOf("a"))

        repository.removeCode()

        assertFalse(repository.isSet())
        assertFalse(repository.matches("4821"))
        assertFalse(database.conversationDao().getConversationById("a")!!.isHidden)
    }

    @Test
    fun `an invalid code hides nothing`() = runTest {
        insert("a")

        runCatching { repository.setCode("12", listOf("a")) }

        assertFalse(database.conversationDao().getConversationById("a")!!.isHidden)
    }

    // Guess budget

    @Test
    fun `after the budget of wrong code-shaped guesses even the right code is refused, until the lock`() = runTest {
        repository.setCode("4821", emptyList())
        repeat(HiddenCodePolicy.MAX_FAILED_GUESSES) { repository.matches("%04d".format(1000 + it)) }

        assertFalse("the budget is spent", repository.matches("4821"))

        repository.onLocked()

        assertTrue("the lock gives the budget back", repository.matches("4821"))
    }

    @Test
    fun `the same wrong guess again does not spend the budget`() = runTest {
        repository.setCode("4821", emptyList())
        repeat(HiddenCodePolicy.MAX_FAILED_GUESSES * 2) { repository.matches("1234") }

        assertTrue(repository.matches("4821"))
    }

    @Test
    fun `searches that are not code-shaped do not spend the budget`() = runTest {
        repository.setCode("4821", emptyList())
        repeat(HiddenCodePolicy.MAX_FAILED_GUESSES * 3) { repository.matches("ana$it") }

        assertTrue(repository.matches("4821"))
    }

    @Test
    fun `setting a new code gives the budget back`() = runTest {
        repository.setCode("4821", emptyList())
        repeat(HiddenCodePolicy.MAX_FAILED_GUESSES) { repository.matches("%04d".format(1000 + it)) }

        repository.setCode("5555", emptyList())

        assertTrue(repository.matches("5555"))
    }

    @Test
    fun `a failing tagger answers false and throws nothing`() = runTest {
        repository.setCode("4821", emptyList())
        tagger.fail = true

        assertFalse(repository.matches("4821"))
    }

    private suspend fun insert(id: String) {
        database.conversationDao().insertConversation(
            ConversationEntity(id = id, displayName = id, participants = "[]", timestamp = 1L, type = "DIRECT"),
        )
    }

    /** HMAC-SHA256 over salt and code under a fixed key, counting calls, with the keys switchable off. */
    private class CountingTagger : HiddenCodeTagger {
        var calls = 0
        var keysHeld = true
        var fail = false

        override fun hiddenCodeTag(salt: ByteArray, code: ByteArray): ByteArray? {
            calls++
            if (fail) throw IllegalStateException("boom")
            if (!keysHeld) return null
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(ByteArray(32) { 7 }, "HmacSHA256"))
            return mac.doFinal(salt + code)
        }
    }
}
