package com.nyx.nyxchat.data.repository

import com.nyx.nyxchat.data.local.preferences.UserPreferences
import com.nyx.nyxchat.domain.repository.AccountSupersededRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** [AccountSupersededRepository] in [UserPreferences], written with `commit()`. */
@Singleton
class AccountSupersededRepositoryImpl @Inject constructor(
    private val preferences: UserPreferences,
) : AccountSupersededRepository {
    private val state = MutableStateFlow(preferences.getLong(KEY, 0L) > 0L)

    override val isSuperseded: StateFlow<Boolean> = state.asStateFlow()

    override fun markSuperseded() {
        preferences.saveLong(KEY, 1L)
        state.value = true
    }

    companion object {
        const val KEY = "account_superseded"
    }
}
