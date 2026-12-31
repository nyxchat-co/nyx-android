package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.domain.devices.MainReplacedGuard
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** [MainReplacedGuard] in [UserPreferences]. */
@Singleton
class UserMainReplacedGuard @Inject constructor(
    private val preferences: UserPreferences,
) : MainReplacedGuard {

    private val state = MutableStateFlow(preferences.getLong(KEY, 0L) > 0L)

    override val isReplaced: StateFlow<Boolean> = state.asStateFlow()

    override fun markReplaced() {
        preferences.saveLong(KEY, 1L)
        state.value = true
    }

    override fun confirm() {
        preferences.removeValue(KEY)
        // What the device before told of its level says nothing of the new one
        preferences.removeValue(StoredMainDeviceLevel.KEY)
        preferences.removeValue(StoredMainDeviceLevel.KEY_UNTAKEN)
        state.value = false
    }

    private companion object {
        const val KEY = "main_device_replaced"
    }
}
