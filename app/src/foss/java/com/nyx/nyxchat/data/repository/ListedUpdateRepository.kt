package com.nyx.nyxchat.data.repository

import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import com.nyx.nyxchat.domain.version.model.FlexibleUpdate
import com.nyx.nyxchat.domain.version.model.SoftUpdate
import com.nyx.nyxchat.domain.version.repository.FlexibleUpdateRepository
import com.nyx.nyxchat.domain.version.repository.InAppUpdateRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The update flows of a build that is not on Google Play: the app store that installed it updates it. The
 * announced build is offered as it is, and the person's tap opens the link of the install channel.
 */
@Singleton
class ListedUpdateRepository @Inject constructor() :
    InAppUpdateRepository,
    FlexibleUpdateRepository {
    private val _flexibleUpdate = MutableStateFlow<FlexibleUpdate>(FlexibleUpdate.None)
    override val flexibleUpdate: StateFlow<FlexibleUpdate> = _flexibleUpdate.asStateFlow()

    override suspend fun checkFlexibleUpdate(soft: SoftUpdate?) {
        _flexibleUpdate.value = soft?.let { FlexibleUpdate.Available(it.versionCode.toInt()) } ?: FlexibleUpdate.None
    }

    override suspend fun startImmediateUpdate(launcher: ActivityResultLauncher<IntentSenderRequest>): Boolean = false

    override suspend fun startFlexibleUpdate(launcher: ActivityResultLauncher<IntentSenderRequest>): Boolean = false

    override suspend fun completeUpdate() = Unit
}
