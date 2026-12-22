package com.nyx.nyxchat.domain.invite.usecase

import com.nyx.nyxchat.domain.repository.MediatorEndpointRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/**
 * Unit tests for [GetMediatorServiceEndpointUseCase]: it returns exactly what
 * [MediatorEndpointRepository] holds.
 */
class GetMediatorServiceEndpointUseCaseTest {

    private val repository: MediatorEndpointRepository = mock()
    private val useCase = GetMediatorServiceEndpointUseCase(repository)

    @Test
    fun `returns the mediator service endpoint`() {
        whenever(repository.getServiceEndpoint()).thenReturn("https://mediator.example.org")

        assertEquals("https://mediator.example.org", useCase())
    }

    @Test
    fun `returns null when no mediator is configured`() {
        whenever(repository.getServiceEndpoint()).thenReturn(null)

        assertNull(useCase())
    }
}
