package com.nyx.nyxchat.domain.contact.usecase

import com.nyx.nyxchat.domain.NoParamsUseCase
import com.nyx.nyxchat.domain.model.Contact
import com.nyx.nyxchat.domain.repository.ContactRepository
import javax.inject.Inject

/**
 * Use case for getting all currently selected contacts.
 * Used to determine which contacts are selected before starting a chat.
 */
class GetSelectedContactsUseCase @Inject constructor(
    private val contactRepository: ContactRepository,
) : NoParamsUseCase<List<Contact>> {

    override suspend fun invoke(): List<Contact> = contactRepository.getSelectedContacts()
}
