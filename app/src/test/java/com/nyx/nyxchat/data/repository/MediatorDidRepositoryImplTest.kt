package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.database.dao.AccountDao
import com.nyx.nyxchat.data.local.database.entity.AccountEntity
import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.domain.auth.KeyGate
import com.nyx.nyxchat.domain.auth.KeyGateClosedException
import com.nyx.nyxchat.domain.model.DidCommTypes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import uniffi.navia_core.DidCommException

/** Unit tests for [MediatorDidRepositoryImpl]. */
class MediatorDidRepositoryImplTest {

    private val accountDao: AccountDao = mock()
    private val naviaManager: NaviaManager = mock()
    private val repository = MediatorDidRepositoryImpl({ accountDao }, naviaManager)

    private fun account(mediatorDid: String?) = AccountEntity(displayName = null, avatar = null, mediatorDid = mediatorDid)

    @Test
    fun `reads the mediator DID from the account row`() = runTest {
        whenever(accountDao.get()).thenReturn(account("did:peer:2.own"))

        assertEquals("did:peer:2.own", repository.getOwnMediatorDid())
    }

    @Test
    fun `returns null when no DID is stored`() = runTest {
        whenever(accountDao.get()).thenReturn(null)

        assertNull(repository.getOwnMediatorDid())
    }

    @Test
    fun `get or create returns the stored DID without minting another`() = runTest {
        whenever(accountDao.get()).thenReturn(account("did:peer:2.own"))

        assertEquals("did:peer:2.own", repository.getOrCreateOwnMediatorDid())
        verify(naviaManager, never()).generateDid(any(), any())
    }

    @Test
    fun `get or create mints an AUTH DID and saves it to the account row when none is stored`() = runTest {
        whenever(accountDao.get()).thenReturn(null)
        whenever(naviaManager.generateDid(DidCommTypes.AUTH, emptyList())).thenReturn("did:peer:2.minted")

        assertEquals("did:peer:2.minted", repository.getOrCreateOwnMediatorDid())
        verify(accountDao).setMediatorDid("did:peer:2.minted")
    }

    @Test
    fun `get or create returns null and saves nothing when Navia cannot mint`() = runTest {
        whenever(accountDao.get()).thenReturn(null)
        whenever(naviaManager.generateDid(any(), any()))
            .thenAnswer { throw DidCommException.DidGenerationException("DID generation error") }

        assertNull(repository.getOrCreateOwnMediatorDid())
        verify(accountDao, never()).setMediatorDid(anyOrNull())
    }

    @Test
    fun `get or create still returns the minted DID when saving it fails`() = runTest {
        whenever(accountDao.get()).thenReturn(null)
        whenever(naviaManager.generateDid(DidCommTypes.AUTH, emptyList())).thenReturn("did:peer:2.minted")
        whenever(accountDao.setMediatorDid(anyOrNull())).thenAnswer { throw IllegalStateException("disk full") }

        assertEquals("did:peer:2.minted", repository.getOrCreateOwnMediatorDid())
    }

    @Test
    fun `get or create hands out no DID that the closed session could not store`() = runTest {
        whenever(accountDao.get()).thenReturn(null)
        whenever(naviaManager.generateDid(DidCommTypes.AUTH, emptyList())).thenReturn("did:peer:2.minted")
        whenever(accountDao.setMediatorDid(anyOrNull())).thenAnswer { throw KeyGateClosedException(KeyGate.Site.DATABASE_PASSPHRASE) }

        assertTrue(runCatching { repository.getOrCreateOwnMediatorDid() }.exceptionOrNull() is KeyGateClosedException)
    }

    @Test
    fun `get or create lets a cancellation through`() = runTest {
        whenever(accountDao.get()).thenReturn(null)
        whenever(naviaManager.generateDid(any(), any())).thenAnswer { throw CancellationException("cancelled") }

        assertTrue(runCatching { repository.getOrCreateOwnMediatorDid() }.exceptionOrNull() is CancellationException)
    }

    @Test
    fun `get or create mints once when two callers meet before the first DID is stored`() = runTest {
        var stored: String? = null
        whenever(accountDao.get()).thenAnswer { stored?.let(::account) }
        whenever(accountDao.setMediatorDid(anyOrNull())).thenAnswer { stored = it.getArgument(0) }
        val gate = CompletableDeferred<String>()
        whenever(naviaManager.generateDid(any(), any())).doSuspendableAnswer { gate.await() }

        val first = async { repository.getOrCreateOwnMediatorDid() }
        val second = async { repository.getOrCreateOwnMediatorDid() }
        advanceUntilIdle()
        gate.complete("did:peer:2.minted")

        assertEquals("did:peer:2.minted", first.await())
        assertEquals("did:peer:2.minted", second.await())
        verify(naviaManager, times(1)).generateDid(any(), any())
    }
}
