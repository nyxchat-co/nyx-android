package com.nyx.nyxchat.domain.user.usecase

import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.control.usecase.FlushControlOutboxUseCase
import com.nyx.nyxchat.domain.repository.ControlOutboxRepository
import com.nyx.nyxchat.domain.sync.SentSync
import com.nyx.nyxchat.domain.user.ProfilePictureRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Sets our profile picture from the photo at a URI, or removes it. The picture is made on this
 * device, stored, and owed to every direct contact ([ControlOutboxRepository.setAvatar]); the
 * flush runs in the application scope, so leaving Settings right after does not cancel the send.
 */
class SetProfilePictureUseCase @Inject constructor(
    private val pictures: ProfilePictureRepository,
    private val controlOutbox: ControlOutboxRepository,
    private val flush: FlushControlOutboxUseCase,
    @ApplicationScope private val scope: CoroutineScope,
    private val sync: SentSync = SentSync.None,
) {
    enum class Result { SET, UNREADABLE, FAILED }

    /** Sets the picture [uri] holds, or removes ours when [uri] is null. */
    suspend operator fun invoke(uri: String?): Result {
        val jpeg = if (uri == null) null else pictures.makeFrom(uri) ?: return Result.UNREADABLE
        if (!controlOutbox.setAvatar(jpeg)) return Result.FAILED
        scope.launch {
            // Queued first: the flush waits on contacts, and an older picture of another device would be taken meanwhile
            sync.pictureChanged(null)
            flush()
        }
        return Result.SET
    }
}
