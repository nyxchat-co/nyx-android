package com.nyx.nyxchat.ui.notification

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.nyx.nyxchat.domain.backup.PendingBackupRequestStore
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/** Lets the main screen, which is not injected, reach [PendingBackupRequestStore]. */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface PendingBackupRequestStoreProvider {
    fun pendingBackupRequestStore(): PendingBackupRequestStore
}

@Composable
fun rememberPendingBackupRequestStore(): PendingBackupRequestStore {
    val context = LocalContext.current
    return remember(context) {
        EntryPointAccessors.fromApplication(context.applicationContext, PendingBackupRequestStoreProvider::class.java).pendingBackupRequestStore()
    }
}
