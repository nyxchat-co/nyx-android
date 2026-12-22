package com.nyx.nyxchat.domain.contact.usecase

import com.nyx.nyxchat.domain.UseCase
import com.nyx.nyxchat.domain.model.ContactGroup
import com.nyx.nyxchat.domain.repository.ContactRepository
import javax.inject.Inject

/**
 * Use case for getting all contacts grouped alphabetically.
 * Returns contacts organized by first letter for display in the New Contact screen.
 */
class GetAllContactsGroupedUseCase @Inject constructor(
    private val contactRepository: ContactRepository,
) : UseCase<Unit, List<ContactGroup>> {

    override suspend fun invoke(params: Unit): List<ContactGroup> = contactRepository.getAllContactsGrouped()
}
