package com.nyx.nyxchat.data.pay

import androidx.room.Room
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.data.local.database.TestAppDatabase
import com.nyx.nyxchat.data.local.database.entity.PayCodeEntity
import com.nyx.nyxchat.domain.pay.Credential
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The codes the person entered are the credentials of the engine, and the free month's code comes last: it is shown only when no real code was signed. */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class CodeEntitlementSourceTest {
    private val database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), TestAppDatabase::class.java).allowMainThreadQueries().build()
    private val source = CodeEntitlementSource(database.payDao())

    @After
    fun tearDown() = database.close()

    private fun Credential.pair() = kind to value

    private class Case(val name: String, val kept: List<Pair<String, String>>, val credentials: List<Pair<String, String>>)

    @Test
    fun `the free month's code is a credential of kind code, after the real ones`() = runTest {
        listOf(
            Case("nothing", emptyList(), emptyList()),
            Case("the free month alone", listOf(PayCodeEntity.TRIAL to "free"), listOf("code" to "free")),
            Case("a real code beside it comes first", listOf(PayCodeEntity.TRIAL to "free", "code" to "real"), listOf("code" to "real", "code" to "free")),
            Case("a family payer's slot code is no credential", listOf("slot" to "slot-code"), emptyList()),
        ).forEach { case ->
            database.clearAllTables()
            case.kept.forEach { (kind, code) -> source.put(kind, code) }

            assertEquals(case.name, case.credentials, source.credentials().map { it.pair() })
        }
    }

    @Test
    fun `a kind is held once a code of it is kept, and not after it is dropped`() = runTest {
        source.put(PayCodeEntity.TRIAL, "free")
        assertTrue(source.has(PayCodeEntity.TRIAL))
        assertFalse(source.has("code"))

        source.drop(PayCodeEntity.TRIAL, "free")

        assertFalse(source.has(PayCodeEntity.TRIAL))
    }
}
