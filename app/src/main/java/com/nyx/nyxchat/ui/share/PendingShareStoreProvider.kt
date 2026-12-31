package com.nyx.nyxchat.ui.share

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.nyx.nyxchat.domain.share.PendingShareStore
import com.nyx.nyxchat.domain.share.model.SharedContent
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent

/** Lets screens that are not injected, the main screen and the chat, reach [PendingShareStore]. */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface PendingShareStoreProvider {
    fun pendingShareStore(): PendingShareStore
}

@Composable
fun rememberPendingShareStore(): PendingShareStore {
    val context = LocalContext.current
    return remember(context) {
        EntryPointAccessors.fromApplication(context.applicationContext, PendingShareStoreProvider::class.java).pendingShareStore()
    }
}

/**
 * Takes the share the user aimed at [conversationId] and hands it to [onClaimed], once: the claim
 * empties the store, so a recomposition or a rotation finds nothing and a draft is not added twice.
 * A chat that cannot take it calls `handBack`, and the share waits for another chat again.
 */
@Composable
fun SharedContentClaim(conversationId: String, onClaimed: (SharedContent, handBack: () -> Unit) -> Unit) {
    val store = rememberPendingShareStore()
    LaunchedEffect(conversationId) {
        store.claim(conversationId)?.let { content -> onClaimed(content) { store.offer(content) } }
    }
}
