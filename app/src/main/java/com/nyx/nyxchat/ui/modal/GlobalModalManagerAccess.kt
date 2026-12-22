package com.nyx.nyxchat.ui.modal

import androidx.compose.runtime.Composable
import com.nyx.nyxchat.utils.rememberPlatformContext
import dagger.hilt.android.EntryPointAccessors

/** The app-wide modal manager, from the application's component. */
@Composable
fun rememberGlobalModalManager(): GlobalModalManager = EntryPointAccessors.fromApplication(rememberPlatformContext().applicationContext, GlobalModalManagerProvider::class.java).globalModalManager()
