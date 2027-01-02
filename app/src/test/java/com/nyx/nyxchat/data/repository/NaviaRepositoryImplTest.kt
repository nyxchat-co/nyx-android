package com.nyx.nyxchat.data.repository

import android.database.sqlite.SQLiteFullException
import com.nyx.nyxchat.TEST_PEER_BUNDLE
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.whistle.ReceiveDidFactory
import com.nyx.nyxchat.utils.isBusyStore
import com.nyx.nyxchat.utils.isDiskFailure
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.stub
import org.mockito.kotlin.whenever
import uniffi.navia_core.DidCommException

/**
 * Unit tests for [NaviaRepositoryImpl]'s error mapping.
 *
 * The contracts pinned here:
 *  1. A [DidCommException] from the manager still becomes the same [Result.Error] kind it always
 *     did; the cancellation catch sits after it and changes nothing for Navia failures.
 *  2. A [CancellationException] from the manager propagates out of every operation instead of
 *     turning into a `Result.Error`, so a cancelled caller stays cancelled.
 *  3. No [AppError] carries the failure's text, only its type: Navia's text can quote DIDs, and
 *     callers log these errors.
 *
 * The manager's methods are stubbed with an answer that throws rather than with `doThrow`:
 * [DidCommException] is a checked exception to Mockito, and the manager declares no `@Throws`.
 */
class NaviaRepositoryImplTest {

    private val naviaManager: NaviaManager = mock()
    private val receiveDids = object : ReceiveDidFactory {
        override suspend fun create(serviceEndpoint: String, routingKeys: List<String>, conversation: String?, replaces: String?) = naviaManager.generateDid(serviceEndpoint, routingKeys)

        override fun usesMailboxes() = false

        override suspend fun bind(did: String, conversation: String) = Unit

        override suspend fun discard(did: String) = true

        override suspend fun close(did: String) = true
    }
    private val repository = NaviaRepositoryImpl(naviaManager, dagger.Lazy { receiveDids })

    @Test
    fun `a PackingException from the manager still maps to a CryptoError`() = runTest {
        val failure = DidCommException.PackingException("Packing error: unknown recipient")
        naviaManager.stub { onBlocking { packRouted(any(), any(), any()) } doAnswer { throw failure } }

        val result = repository.packRouted(PLAINTEXT, OWN_DID, PEER_DID)

        assertEquals(Result.Error(AppError.CryptoError("Message encryption failed: PackingException")), result)
    }

    @Test
    fun `a DatabaseException from the manager still maps to a DatabaseError on read`() = runTest {
        val failure = DidCommException.DatabaseException("Database error: locked")
        naviaManager.stub { onBlocking { get(any(), any()) } doAnswer { throw failure } }

        val result = repository.getSecureData(CATEGORY, KEY)

        assertEquals(Result.Error(AppError.DatabaseError("Navia database error: DatabaseException")), result)
    }

    @Test
    fun `a busy or full Navia store is still told apart in the error, which keeps none of its text`() = runTest {
        val cases = listOf(
            "(code: 5) database is locked" to (true to false),
            "(code: 13) database or disk is full" to (false to true),
            "(code: 1) no such table: items" to (false to false),
        )
        for ((sqlite, expected) in cases) {
            val text = "Database error: Invalid state: Backend error\nCaused by: error returned from database: $sqlite"
            stubEveryOperationToThrow(DidCommException.DatabaseException(text))

            for (operation in listOf<suspend () -> Any?>({ repository.getSecureData(CATEGORY, KEY) }, { repository.updateSecureData(CATEGORY, KEY, VALUE) })) {
                val error = (operation() as Result.Error).exception

                assertEquals(sqlite, expected, error.isBusyStore() to error.isDiskFailure())
                assertFalse(generateSequence<Throwable>(error) { it.cause }.any { "database is" in it.toString() || "items" in it.toString() })
            }
        }
    }

    @Test
    fun `a store that failed under a ratchet session is thrown, and any other failure is a result`() = runTest {
        val full = SQLiteFullException("database or disk is full (code 13 SQLITE_FULL)")
        for (failure in listOf(full, IllegalStateException())) {
            doAnswer { throw failure }.whenever(naviaManager).startRatchetSession(any(), any(), any())
            doAnswer { throw failure }.whenever(naviaManager).rebindRatchetPeer(any(), any(), any(), any(), any())

            val outcomes = listOf(
                runCatching { repository.startRatchetSession(OWN_DID, PEER_DID, com.nyx.nyxchat.TEST_PEER_BUNDLE) },
                runCatching { repository.rebindRatchetPeer(OWN_DID, PEER_DID, PEER_DID, com.nyx.nyxchat.TEST_PEER_BUNDLE) {} },
            )

            for (outcome in outcomes) assertEquals(failure === full, outcome.exceptionOrNull() === full)
        }
    }

    @Test
    fun `a CancellationException from the manager propagates out of every operation`() = runTest {
        val cancellation = CancellationException("caller cancelled")
        naviaManager.stub {
            onBlocking { generateDid(any(), any()) } doAnswer { throw cancellation }
            onBlocking { packRouted(any(), any(), any()) } doAnswer { throw cancellation }
            onBlocking { insert(any(), any(), any()) } doAnswer { throw cancellation }
            onBlocking { get(any(), any()) } doAnswer { throw cancellation }
            onBlocking { update(any(), any(), any()) } doAnswer { throw cancellation }
            onBlocking { remove(any(), any()) } doAnswer { throw cancellation }
        }
        val operations = listOf(
            Operation("generateDID") { repository.generateDID(SERVICE_ENDPOINT, emptyList()) },
            Operation("packRouted") { repository.packRouted(PLAINTEXT, OWN_DID, PEER_DID) },
            Operation("storeSecureData") { repository.storeSecureData(CATEGORY, KEY, VALUE) },
            Operation("getSecureData") { repository.getSecureData(CATEGORY, KEY) },
            Operation("updateSecureData") { repository.updateSecureData(CATEGORY, KEY, VALUE) },
            Operation("removeSecureData") { repository.removeSecureData(CATEGORY, KEY) },
        )

        for (operation in operations) {
            val outcome: Any? = try {
                operation.call()
            } catch (e: CancellationException) {
                e
            }

            assertSame("${operation.name} did not let the cancellation through", cancellation, outcome)
        }
    }

    @Test
    fun `every DidCommException kind maps to its AppError kind with the type and none of Navia's text`() = runTest {
        val cases = listOf(
            DidCommException.DatabaseException(naviaText()) to AppError.DatabaseError("Navia database error: DatabaseException"),
            DidCommException.ParsingException(naviaText()) to AppError.ValidationError("Invalid data format: ParsingException"),
            DidCommException.DidGenerationException(naviaText()) to AppError.CryptoError("DID generation failed: DidGenerationException"),
            DidCommException.PackingException(naviaText()) to AppError.CryptoError("Message encryption failed: PackingException"),
            DidCommException.UnpackingException(naviaText()) to AppError.CryptoError("Message decryption failed: UnpackingException"),
            DidCommException.ValidationException(naviaText()) to AppError.ValidationError("Validation failed: ValidationException"),
            DidCommException.GeneralException(naviaText()) to AppError.GeneralError("Navia operation failed: GeneralException"),
        )

        for ((failure, expected) in cases) {
            stubEveryOperationToThrow(failure)

            for (operation in operations()) {
                val result = operation.call()

                assertEquals("${operation.name} with ${failure.javaClass.simpleName}", Result.Error(expected), result)
                assertNoNaviaText(operation.name, result)
            }
        }
    }

    @Test
    fun `any other exception maps to the operation's AppError kind with the type and none of its text`() = runTest {
        stubEveryOperationToThrow(IllegalStateException(naviaText()))
        val expected = mapOf(
            "generateDID" to AppError.GeneralError("Failed to generate DID: IllegalStateException"),
            "packRouted" to AppError.GeneralError("Failed to pack message: IllegalStateException"),
            "storeSecureData" to AppError.DatabaseError("Failed to store data: IllegalStateException"),
            "getSecureData" to AppError.DatabaseError("Failed to retrieve data: IllegalStateException"),
            "updateSecureData" to AppError.DatabaseError("Failed to update data: IllegalStateException"),
            "removeSecureData" to AppError.DatabaseError("Failed to remove data: IllegalStateException"),
        )

        for (operation in operations()) {
            val result = operation.call()

            assertEquals(operation.name, Result.Error(expected.getValue(operation.name)), result)
            assertNoNaviaText(operation.name, result)
        }
    }

    @Test
    fun `a rebind of a ratchet peer reaches the manager as given and succeeds when it returns`() = runTest {
        val alongside: suspend () -> Unit = {}

        val result = repository.rebindRatchetPeer(OWN_DID, PEER_DID, NEW_PEER_DID, TEST_PEER_BUNDLE, alongside)

        assertEquals(Result.Success(Unit), result)
        org.mockito.kotlin.verify(naviaManager).rebindRatchetPeer(OWN_DID, PEER_DID, NEW_PEER_DID, TEST_PEER_BUNDLE, alongside)
    }

    @Test
    fun `a failed rebind of a ratchet peer maps to a general error with the type and none of the text`() = runTest {
        val failure = IllegalStateException(naviaText())
        naviaManager.stub { onBlocking { rebindRatchetPeer(any(), any(), any(), any(), any()) } doAnswer { throw failure } }

        val result = repository.rebindRatchetPeer(OWN_DID, PEER_DID, NEW_PEER_DID, TEST_PEER_BUNDLE) {}

        assertEquals(Result.Error(AppError.GeneralError("Failed to move a ratchet session: IllegalStateException")), result)
        assertNoNaviaText("rebindRatchetPeer", result)
    }

    @Test
    fun `a cancelled rebind of a ratchet peer stays cancelled`() = runTest {
        val cancellation = CancellationException("caller cancelled")
        naviaManager.stub { onBlocking { rebindRatchetPeer(any(), any(), any(), any(), any()) } doAnswer { throw cancellation } }

        val outcome = try {
            repository.rebindRatchetPeer(OWN_DID, PEER_DID, NEW_PEER_DID, TEST_PEER_BUNDLE) {}
        } catch (e: CancellationException) {
            e
        }

        assertSame(cancellation, outcome)
    }

    @Test
    fun `a not-found read still answers null`() = runTest {
        val failure = DidCommException.DatabaseException("Database error: Item not found for $PEER_DID")
        naviaManager.stub { onBlocking { get(any(), any()) } doAnswer { throw failure } }

        assertEquals(Result.Success(null), repository.getSecureData(CATEGORY, KEY))
    }

    private fun naviaText() = "askar has no key for $PEER_DID"

    private fun stubEveryOperationToThrow(failure: Exception) {
        naviaManager.stub {
            onBlocking { generateDid(any(), any()) } doAnswer { throw failure }
            onBlocking { packRouted(any(), any(), any()) } doAnswer { throw failure }
            onBlocking { insert(any(), any(), any()) } doAnswer { throw failure }
            onBlocking { get(any(), any()) } doAnswer { throw failure }
            onBlocking { update(any(), any(), any()) } doAnswer { throw failure }
            onBlocking { remove(any(), any()) } doAnswer { throw failure }
        }
    }

    private fun assertNoNaviaText(operation: String, result: Any?) {
        val error = (result as Result.Error).exception
        assertFalse("$operation error carries Navia's text: ${error.message}", error.message.orEmpty().contains("did:"))
        assertFalse("$operation error carries Navia's text: ${error.message}", error.message.orEmpty().contains("askar"))
        assertNull("$operation error keeps the Navia failure as its cause", error.cause)
    }

    private fun operations() = listOf(
        Operation("generateDID") { repository.generateDID(SERVICE_ENDPOINT, emptyList()) },
        Operation("packRouted") { repository.packRouted(PLAINTEXT, OWN_DID, PEER_DID) },
        Operation("storeSecureData") { repository.storeSecureData(CATEGORY, KEY, VALUE) },
        Operation("getSecureData") { repository.getSecureData(CATEGORY, KEY) },
        Operation("updateSecureData") { repository.updateSecureData(CATEGORY, KEY, VALUE) },
        Operation("removeSecureData") { repository.removeSecureData(CATEGORY, KEY) },
    )

    private class Operation(val name: String, val call: suspend () -> Any?)

    private companion object {
        const val OWN_DID = "did:peer:2.own"
        const val PEER_DID = "did:peer:2.peer"
        const val NEW_PEER_DID = "did:peer:2.newpeer"
        const val SERVICE_ENDPOINT = "https://mediator.example/didcomm"
        const val PLAINTEXT = """{"id":"m-1","type":"https://didcomm.org/basicmessage/2.0/message","body":"hi"}"""
        const val CATEGORY = "contacts"
        const val KEY = "k-1"
        const val VALUE = "stored"
    }
}
