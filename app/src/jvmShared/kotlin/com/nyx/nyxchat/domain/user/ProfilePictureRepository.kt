package com.nyx.nyxchat.domain.user

import com.nyx.nyxchat.domain.model.AvatarRef
import kotlinx.coroutines.flow.Flow

/** Our profile picture: making it from a photo the user picked, and what is shown of it. */
interface ProfilePictureRepository {

    /** Our picture as a Coil model while we have one, null while we have none. */
    fun observeOwn(): Flow<AvatarRef?>

    /** The JPEG a photo at [uri] makes (square, at most 256 px and 32 768 bytes), or null when it cannot be read or is no still photo. */
    suspend fun makeFrom(uri: String): ByteArray?

    /** Whether the user has read the notice that shared pictures let contacts tell they know the same person. */
    suspend fun isNoticeSeen(): Boolean

    suspend fun markNoticeSeen()
}
