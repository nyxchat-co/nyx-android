package com.nyx.nyxchat.domain.contact.usecase

import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.model.Contact
import com.nyx.nyxchat.domain.repository.ContactRepository
import javax.inject.Inject

/**
 * Use case for toggling contact selection state.
 * Handles selecting/deselecting contacts for starting new chats.
 */
class ToggleContactSelectionUseCase @Inject constructor(
    private val contactRepository: ContactRepository,
) : UseCase<String, Contact> {

    override suspend fun invoke(params: String): Contact = contactRepository.toggleContactSelection(params)
}
