package com.nyx.nyxchat.domain.websocket.usecase

import com.nyx.nyxchat.domain.repository.MediatorDidRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Unit tests for [GetServerDidUseCase]: it returns exactly what [MediatorDidRepository] holds.
 */
class GetServerDidUseCaseTest {

    private val mediatorDidRepository: MediatorDidRepository = mock()
    private val useCase = GetServerDidUseCase(mediatorDidRepository)

    @Test
    fun `returns the stored mediator DID`() = runTest {
        whenever(mediatorDidRepository.getOwnMediatorDid()).thenReturn("did:peer:2.own")

        val result = useCase()

        assertEquals("did:peer:2.own", result)
        verify(mediatorDidRepository).getOwnMediatorDid()
    }

    @Test
    fun `returns null before a mediator DID exists`() = runTest {
        whenever(mediatorDidRepository.getOwnMediatorDid()).thenReturn(null)

        assertNull(useCase())
    }
}
