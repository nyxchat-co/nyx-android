package com.nyx.nyxchat.domain.conversation.usecase

import com.nyx.nyxchat.domain.repository.MessageRepository
import com.nyx.nyxchat.util.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
class ObserveUnreadCountUseCaseTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val messageRepository: MessageRepository = mock()
    private val useCase = ObserveUnreadCountUseCase(messageRepository)

    @Test
    fun `should forward every unread count the repository emits`() = runTest {
        // Given
        whenever(messageRepository.observeUnreadCount()).thenReturn(flowOf(0, 3, 12))

        // When
        val emissions = useCase().toList()

        // Then
        assertEquals(listOf(0, 3, 12), emissions)
    }

    @Test
    fun `should emit zero when no conversation has unread messages`() = runTest {
        // Given
        whenever(messageRepository.observeUnreadCount()).thenReturn(flowOf(0))

        // When
        val emissions = useCase().toList()

        // Then
        assertEquals(listOf(0), emissions)
    }
}
