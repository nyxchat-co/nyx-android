package com.nyx.nyxchat.domain.whistle.usecase

import com.nyx.nyxchat.domain.model.AppError
import com.nyx.nyxchat.domain.model.Result
import com.nyx.nyxchat.domain.whistle.repository.WhistleRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

/**
 * Unit tests for [OpenWhistleUseCase]: what reaches the repository, and what is refused before it.
 *
 * U+0000 never counts as text (`docs/protocols/whistles.md`, "Messages, receipts and the ratchet"). The repository strips it again before
 * packing; these tests pin that the use case already measures and hands over the text without it,
 * so a draft of nothing but U+0000 is refused here rather than one layer down.
 */
class OpenWhistleUseCaseTest {

    private val whistleRepository: WhistleRepository = mock()
    private val useCase = OpenWhistleUseCase(whistleRepository)

    private companion object {
        const val ORG_ID = "org_demo_news"
        const val OPENER_DID = "did:peer:opener"
        const val CONVERSATION_ID = "conv-1"
    }

    private suspend fun givenOpenSucceeds() {
        whenever(whistleRepository.openWhistle(any(), any(), any()))
            .thenReturn(Result.Success(CONVERSATION_ID))
    }

    @Test
    fun `should refuse text made only of U+0000 before reaching the repository`() = runTest {
        // When
        val result = useCase(ORG_ID, OPENER_DID, "\u0000\u0000")

        // Then
        assertValidationError(result)
        verify(whistleRepository, never()).openWhistle(any(), any(), any())
    }

    @Test
    fun `should refuse text of U+0000 and whitespace as empty`() = runTest {
        // When
        val result = useCase(ORG_ID, OPENER_DID, "\u0000 \n\t\u0000")

        // Then
        assertValidationError(result)
        verify(whistleRepository, never()).openWhistle(any(), any(), any())
    }

    @Test
    fun `should hand the repository the text without U+0000 and trimmed`() = runTest {
        // Given
        givenOpenSucceeds()

        // When
        val result = useCase(ORG_ID, OPENER_DID, "\u0000 hi \u0000")

        // Then
        assertEquals(Result.Success(CONVERSATION_ID), result)
        verify(whistleRepository).openWhistle(eq(ORG_ID), eq(OPENER_DID), eq("hi"))
    }

    @Test
    fun `should measure the limit after removing U+0000`() = runTest {
        // Given
        givenOpenSucceeds()
        val atLimit = "x".repeat(OpenWhistleUseCase.MAX_FIRST_MESSAGE_LENGTH)

        // When
        val result = useCase(ORG_ID, OPENER_DID, "$atLimit\u0000\u0000")

        // Then
        assertEquals(Result.Success(CONVERSATION_ID), result)
        verify(whistleRepository).openWhistle(eq(ORG_ID), eq(OPENER_DID), eq(atLimit))
    }

    @Test
    fun `should refuse text over 16 000 characters`() = runTest {
        // When
        val result = useCase(
            ORG_ID,
            OPENER_DID,
            "x".repeat(OpenWhistleUseCase.MAX_FIRST_MESSAGE_LENGTH + 1),
        )

        // Then
        assertValidationError(result)
        verify(whistleRepository, never()).openWhistle(any(), any(), any())
    }

    @Test
    fun `should hand back the network error of a socket that did not come back in time`() = runTest {
        // Given a repository whose bounded wait for the socket ran out
        val notConnected = Result.Error(AppError.NetworkError("WebSocket not connected"))
        whenever(whistleRepository.openWhistle(any(), any(), any())).thenReturn(notConnected)

        // When
        val result = useCase(ORG_ID, OPENER_DID, "hi")

        // Then unchanged, so the screen shows it as "No connection" rather than a generic failure
        assertEquals(notConnected, result)
    }

    private fun assertValidationError(result: Result<String>) {
        assertTrue("expected a refusal, got $result", result is Result.Error)
        assertTrue((result as Result.Error).exception is AppError.ValidationError)
    }
}
