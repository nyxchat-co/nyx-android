package com.nyx.nyxchat.data.wake

import android.content.Context
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.wake.repository.StayConnectedRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** [StayConnectedRepository] over [WakeStreamService] and the wake store. */
@Singleton
class StayConnectedRepositoryImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: WakeTagStore,
    @IoDispatcher private val io: CoroutineDispatcher,
) : StayConnectedRepository {

    override suspend fun set(enabled: Boolean) {
        if (enabled) WakeStreamService.start(context) else WakeStreamService.stop(context)
    }

    override suspend fun forget() {
        WakeStreamService.stop(context)
        withContext(io) { store.clear() }
    }
}
