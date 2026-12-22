package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.domain.repository.DeviceEpochRepository
import javax.inject.Inject
import javax.inject.Singleton

/** [DeviceEpochRepository] in [UserPreferences], written with `commit()` so a crash cannot lose it. */
@Singleton
class DeviceEpochRepositoryImpl @Inject constructor(
    private val preferences: UserPreferences,
) : DeviceEpochRepository {
    override fun get(): Long? = preferences.getLong(KEY, 0L).takeIf { it > 0L }

    override fun set(epoch: Long) = preferences.saveLong(KEY, epoch)

    override fun clear() = preferences.removeValue(KEY)

    companion object {
        const val KEY = "device_epoch"
    }
}
