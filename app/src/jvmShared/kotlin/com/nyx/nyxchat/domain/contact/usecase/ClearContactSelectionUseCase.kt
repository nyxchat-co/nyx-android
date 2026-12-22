package com.nyx.nyxchat.domain.contact.usecase

import com.nyx.nyxchat.domain.NoParamsUseCase
import com.nyx.nyxchat.domain.repository.ContactRepository
import javax.inject.Inject

/** Drops the contact selection, so a screen opens with nothing chosen. */
class ClearContactSelectionUseCase @Inject constructor(
    private val contactRepository: ContactRepository,
) : NoParamsUseCase<Unit> {

    override suspend fun invoke() = contactRepository.clearSelections()
}
