package com.nyx.nyxchat.ui.notification

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.nyx.nyxchat.domain.reminder.PendingNoteRequestStore
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/** Lets the main screen, which is not injected, reach [PendingNoteRequestStore]. */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface PendingNoteRequestStoreProvider {
    fun pendingNoteRequestStore(): PendingNoteRequestStore
}

@Composable
fun rememberPendingNoteRequestStore(): PendingNoteRequestStore {
    val context = LocalContext.current
    return remember(context) {
        EntryPointAccessors.fromApplication(context.applicationContext, PendingNoteRequestStoreProvider::class.java).pendingNoteRequestStore()
    }
}
