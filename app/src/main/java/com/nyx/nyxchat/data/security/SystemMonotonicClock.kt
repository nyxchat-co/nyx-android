package com.nyx.nyxchat.data.security

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** [MonotonicClock] over [SystemClock.elapsedRealtime] and `Settings.Global.BOOT_COUNT`. */
@Singleton
class SystemMonotonicClock
@Inject
constructor(
    @ApplicationContext private val context: Context,
) : MonotonicClock {
    override fun elapsedRealtimeMs(): Long = SystemClock.elapsedRealtime()

    override fun bootCount(): Int = try {
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, MonotonicClock.UNKNOWN_BOOT_COUNT)
    } catch (e: SecurityException) {
        MonotonicClock.UNKNOWN_BOOT_COUNT
    }
}
