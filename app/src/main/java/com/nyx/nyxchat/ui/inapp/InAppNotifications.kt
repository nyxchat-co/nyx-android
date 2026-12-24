package com.nyx.nyxchat.ui.inapp

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

/** Gives the root of the app the singleton notifier, and keeps what its banner shows while the activity is recreated. */
@HiltViewModel
class InAppNotifierViewModel @Inject constructor(val notifier: InAppNotifier, auth: AuthenticationStateManager) : ViewModel() {
    val controller = NoticeController(viewModelScope, auth.isLocked)
}

/**
 * Makes [LocalInAppNotifier] the app's notifier for [content] and puts the banner above it. The
 * banner lives in a popup window, so it also sits above a sheet or a confirmation, which are
 * windows of their own.
 */
@Composable
fun InAppNotifications(content: @Composable () -> Unit) {
    val notifier = hiltViewModel<InAppNotifierViewModel>().notifier
    CompositionLocalProvider(LocalInAppNotifier provides notifier, content = content)
}
