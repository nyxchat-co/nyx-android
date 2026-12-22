package com.nyx.nyxchat.data.security

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.ConversationEntity
import com.nyx.nyxchat.data.local.database.entity.HiddenCodeEntity
import com.nyx.nyxchat.data.transfer.DeviceWipeImpl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The duress erase takes the secret code and every hidden chat with the rest of the database:
 * both live in the one file whose directory the wipe empties, so a duress unlock leaves neither a
 * code row nor a hidden conversation, and a database opened afterwards starts with no code set.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = com.nyx.nyxchat.TestNyxChatApplication::class)
class HiddenCodeWipeTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val name = "hidden-code-wipe.db"
    private var database: TestAppDatabase? = null

    private fun open(): TestAppDatabase = Room.databaseBuilder(context, TestAppDatabase::class.java, name)
        .allowMainThreadQueries()
        .build()
        .also { database = it }

    @After
    fun tearDown() {
        database?.close()
        context.deleteDatabase(name)
    }

    @Test
    fun `the code row and a hidden conversation share the file the duress wipe empties`() = runTest {
        val db = open()
        db.hiddenCodeDao().put(HiddenCodeEntity(salt = ByteArray(16) { 1 }, tag = ByteArray(32) { 2 }))
        db.conversationDao().insertConversation(
            ConversationEntity(id = "secret", displayName = "Secret", participants = "[]", timestamp = 1L, type = "DIRECT", isHidden = true),
        )
        assertNotNull(db.hiddenCodeDao().get())
        val databases = context.getDatabasePath(name).parentFile!!
        assertTrue(context.getDatabasePath(name).exists())

        DeviceWipeImpl(
            closeStores = { db.close() },
            directories = { listOf(databases) },
            eraseKeystore = {},
            ioDispatcher = Dispatchers.Unconfined,
        ).wipe()

        assertTrue("the database file is gone", !context.getDatabasePath(name).exists())
        val reopened = open()
        assertNull("no code survives the wipe", reopened.hiddenCodeDao().get())
        assertNull("no hidden conversation survives", reopened.conversationDao().getConversationById("secret"))
        assertEquals(0, reopened.conversationDao().observeHiddenConversations().first().size)
    }
}
