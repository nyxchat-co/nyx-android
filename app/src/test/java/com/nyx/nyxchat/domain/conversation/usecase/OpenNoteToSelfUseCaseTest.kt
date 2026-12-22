package com.nyx.nyxchat.domain.conversation.usecase

import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.repository.MessageRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

class OpenNoteToSelfUseCaseTest {

    private val messageRepository: MessageRepository = mock()
    private val useCase = OpenNoteToSelfUseCase(messageRepository)

    @Test
    fun `should hand back the account's note, which the repository finds or creates`() = runTest {
        // Given
        val note = Conversation.noteToSelf(id = "note-1")
        whenever(messageRepository.getOrCreateNoteToSelf()).thenReturn(note)

        // When
        val opened = useCase()

        // Then
        assertEquals(note, opened)
        verify(messageRepository).getOrCreateNoteToSelf()
    }
}
