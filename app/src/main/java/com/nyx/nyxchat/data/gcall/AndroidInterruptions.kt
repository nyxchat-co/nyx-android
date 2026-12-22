package com.nyx.nyxchat.data.gcall

import android.app.NotificationManager
import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** The interruption filter of the system: only "all" lets a ring through. */
class AndroidInterruptions @Inject constructor(
    @ApplicationContext private val context: Context,
) : Interruptions {
    override fun allowed(): Boolean = context.getSystemService(NotificationManager::class.java)?.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL
}
