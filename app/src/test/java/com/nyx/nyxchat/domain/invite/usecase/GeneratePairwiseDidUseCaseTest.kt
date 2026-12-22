package com.nyx.nyxchat.domain.invite.usecase

import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.repository.NaviaRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Unit tests for [GeneratePairwiseDidUseCase]: Navia generates the DID with exactly the endpoint
 * and routing keys given, and its result comes back untouched.
 */
class GeneratePairwiseDidUseCaseTest {

    private val naviaRepository: NaviaRepository = mock()
    private val useCase = GeneratePairwiseDidUseCase(naviaRepository)

    private val endpoint = "https://mediator.example.org"
    private val routingKeys = listOf("did:peer:2.EzMediator")

    @Test
    fun `returns the DID Navia generated for the mediator routing`() = runTest {
        whenever(naviaRepository.generateDID(endpoint, routingKeys)).thenReturn(Result.Success("did:peer:2.EzPairwise"))

        val result = useCase(serviceEndpoint = endpoint, routingKeys = routingKeys)

        assertEquals(Result.Success("did:peer:2.EzPairwise"), result)
        verify(naviaRepository).generateDID(serviceEndpoint = endpoint, routingKeys = routingKeys)
    }

    @Test
    fun `returns the error Navia reported`() = runTest {
        val error = Result.Error(AppError.CryptoError("navia unavailable"))
        whenever(naviaRepository.generateDID(endpoint, routingKeys)).thenReturn(error)

        val result = useCase(serviceEndpoint = endpoint, routingKeys = routingKeys)

        assertEquals(error, result)
    }
}
