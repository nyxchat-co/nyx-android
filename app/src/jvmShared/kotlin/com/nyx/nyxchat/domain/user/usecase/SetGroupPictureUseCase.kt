package com.nyx.nyxchat.domain.user.usecase

import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.control.usecase.FlushControlOutboxUseCase
import com.nyx.nyxchat.domain.repository.ControlOutboxRepository
import com.nyx.nyxchat.domain.repository.FlushCause
import com.nyx.nyxchat.domain.user.ProfilePictureRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Sets the picture of a group we created from the photo at a URI, or removes it, and owes it to every other member. */
class SetGroupPictureUseCase @Inject constructor(
    private val pictures: ProfilePictureRepository,
    private val controlOutbox: ControlOutboxRepository,
    private val flush: FlushControlOutboxUseCase,
    @ApplicationScope private val scope: CoroutineScope,
) {
    /** Whether the group's picture changed: false when the photo cannot be made into one, or for a group we did not create. */
    suspend operator fun invoke(groupId: String, uri: String?): Boolean {
        val jpeg = if (uri == null) null else pictures.makeFrom(uri) ?: return false
        if (!controlOutbox.setGroupAvatar(groupId, jpeg)) return false
        scope.launch { flush(FlushCause.Chat(groupId)) }
        return true
    }
}
