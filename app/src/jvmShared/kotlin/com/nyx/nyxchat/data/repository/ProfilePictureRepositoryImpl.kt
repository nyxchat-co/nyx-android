package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.attachments.AttachmentSources
import com.nyx.nyxchat.data.attachments.media.AvatarMaker
import com.nyx.nyxchat.data.local.database.dao.AccountDao
import com.nyx.nyxchat.data.local.database.dao.AvatarDao
import com.nyx.nyxchat.data.local.database.endOnLock
import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.model.AvatarRef
import com.nyx.nyxchat.domain.user.ProfilePictureRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ProfilePictureRepositoryImpl @Inject constructor(
    private val avatarDao: AvatarDao,
    private val accountDao: AccountDao,
    private val maker: AvatarMaker,
    private val sources: AttachmentSources,
    private val preferences: UserPreferences,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : ProfilePictureRepository {

    override fun observeOwn(): Flow<AvatarRef?> = combine(avatarDao.observeHasOwn().endOnLock(), accountDao.observeAvatarRev().endOnLock()) { has, rev ->
        if (has) AvatarRef(null, rev ?: 0) else null
    }

    override suspend fun makeFrom(uri: String): ByteArray? = withContext(ioDispatcher) {
        try {
            sources.open(uri).use { maker.make(it, sizeHint = null) }
        } catch (e: IOException) {
            null
        }
    }

    override suspend fun isNoticeSeen(): Boolean = withContext(ioDispatcher) { preferences.getString(NOTICE_SEEN_KEY) != null }

    override suspend fun markNoticeSeen() = withContext(ioDispatcher) { preferences.saveString(NOTICE_SEEN_KEY, "1") }

    private companion object {
        const val NOTICE_SEEN_KEY = "profile_picture_notice_seen"
    }
}
