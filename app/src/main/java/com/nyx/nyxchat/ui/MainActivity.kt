/*
 * Copyright (C) 2022 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * Modifications Copyright (C) 2025-2026 Nyx Chat D.O.O., under the GNU AGPL version 3
 */

package com.nyx.nyxchat.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.appearance.usecase.ObserveThemeModeUseCase
import com.nyx.nyxchat.domain.chat.usecase.ObserveMessageTextSizeUseCase
import com.nyx.nyxchat.domain.notification.IncomingNotificationsClearer
import com.nyx.nyxchat.domain.security.usecase.ObserveScreenSecurityUseCase
import com.nyx.nyxchat.domain.websocket.WebSocketInitializer
import com.nyx.nyxchat.ui.inapp.InAppNotifier
import com.nyx.nyxchat.ui.notification.NotificationIntents
import com.nyx.nyxchat.ui.notification.NotificationPermissionRequester
import com.nyx.nyxchat.ui.notification.NotificationRouteHandler
import com.nyx.nyxchat.ui.security.LaunchIntents
import com.nyx.nyxchat.ui.security.LocalScreenSecurity
import com.nyx.nyxchat.ui.security.ProcessInstanceState
import com.nyx.nyxchat.ui.security.TapjackProtection
import com.nyx.nyxchat.ui.security.applyScreenSecurity
import com.nyx.nyxchat.ui.security.excludeFromAutofill
import com.nyx.nyxchat.ui.security.hideRecentsThumbnail
import com.nyx.nyxchat.ui.settings.fullScreenIntentNotice
import com.nyx.nyxchat.ui.theme.ApplyWindowTheme
import com.nyx.nyxchat.ui.theme.LocalMessageTextSize
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import com.nyx.nyxchat.ui.theme.applyWindowTheme
import com.nyx.nyxchat.ui.theme.nyxColorsFor
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : AppCompatActivity() {
    // Inject WebSocketInitializer to start observing auth state
    @Inject
    lateinit var notifier: InAppNotifier

    @Inject
    lateinit var webSocketInitializer: WebSocketInitializer

    @Inject
    lateinit var notificationPermissionRequester: NotificationPermissionRequester

    @Inject
    lateinit var notificationRouteHandler: NotificationRouteHandler

    @Inject
    lateinit var incomingNotificationsClearer: IncomingNotificationsClearer

    @Inject
    lateinit var observeThemeMode: ObserveThemeModeUseCase

    @Inject
    lateinit var observeMessageTextSize: ObserveMessageTextSizeUseCase

    @Inject
    lateinit var observeScreenSecurity: ObserveScreenSecurityUseCase

    private val navigationViewModel: NavigationViewModel by viewModels()

    // The answer goes to the requester, which hands a grant on, so the push registration can add
    // message wakes without waiting for the next connection (docs/protocols/push.md, "Registration").
    // Settings reads the permission again when it is resumed, and the system remembers a denial.
    private val notificationPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        notificationPermissionRequester.onResult(granted)
        if (granted) offerFullScreenIntent()
    }

    /**
     * A call rings on the full screen only with the full-screen intent access, which Android 14+
     * may hold back (`docs/protocols/calls.md`, "On the device"): right after notifications were allowed, a notice says so and
     * leads to the system screen that grants it. Settings offers the same while it is missing.
     */
    private fun offerFullScreenIntent() {
        fullScreenIntentNotice()?.let(notifier::show)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // Install the splash screen before calling super.onCreate()
        val splashScreen = installSplashScreen()

        // The activity is exported, so its intent is whatever the sender put in it, a Navigation
        // deep link past the PIN say. It acts on a plain launch of itself instead, which keeps only
        // a notification tap's routing extras; they count only with this process's token
        // (NotificationIntents). See LaunchIntents. Set before super.onCreate, so nothing reads the
        // intent as it was sent.
        intent = LaunchIntents.sanitized(this, intent, keptStringExtras = listOf(NotificationIntents.EXTRA_ROUTE, NotificationIntents.EXTRA_CHAT, NotificationIntents.EXTRA_TOKEN))

        // Only state this process saved is restored. State an earlier process left would reopen
        // its back stack, a conversation say, with no PIN asked; see ProcessInstanceState.
        super.onCreate(ProcessInstanceState.current.restorable(savedInstanceState))

        applyScreenCaptureProtection()
        TapjackProtection.apply(window) { notifier.info(R.string.tapjack_obscured_notice) }

        // Edge-to-edge, with the window and the system bars already in the user's palette: the
        // choice is read here, not collected, so the first frame is not drawn in the wrong one.
        // Later changes are applied by ApplyWindowTheme and MyApplicationTheme.
        applyWindowTheme(nyxColorsFor(observeThemeMode().value))

        // The splash stays until the start screen is known, the first thing the UI waits for
        splashScreen.setKeepOnScreenCondition { navigationViewModel.startDestination.value == null }

        // WebSocketInitializer will automatically start observing auth state
        // and connect/disconnect WebSocket based on authentication

        // A tap that created the activity while the process lived on still asks for its tab
        // (docs/protocols/push.md); the app opens on the PIN first unless the session is still usable
        // (NavigationViewModel). An activity recreated in this
        // process keeps its tab, so it does not ask again for the intent it was first started with.
        // One recreated in a new process restores no state and opens on Chats past the PIN: its
        // intent is the one an earlier process started it with, whose token no longer counts.
        if (savedInstanceState == null) notificationRouteHandler.handleStartingIntent(intent)

        // The one POST_NOTIFICATIONS request (docs/protocols/push.md, "Registration"): the system dialog, with
        // no screen of ours in front of it, once the PIN flow or a first transfer or call asks.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                notificationPermissionRequester.requests.collect {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
            }
        }

        setContent {
            val themeMode by observeThemeMode().collectAsStateWithLifecycle()
            val messageTextSize by observeMessageTextSize().collectAsStateWithLifecycle()
            val screenSecurity by observeScreenSecurity().collectAsStateWithLifecycle()
            ApplyWindowTheme(themeMode)
            MyApplicationTheme(themeMode = themeMode) {
                CompositionLocalProvider(LocalMessageTextSize provides messageTextSize, LocalScreenSecurity provides screenSecurity) {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.background,
                    ) {
                        AppContent()
                    }
                }
            }
        }
    }

    /** Marks the saved state as this process's, the one kind [onCreate] restores. */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        ProcessInstanceState.current.stamp(outState)
    }

    /**
     * The user is in the app again, so a message that arrives once they have left is news again:
     * its notification alerts even if the one from before is still in the shade
     * (docs/protocols/push.md, "What a woken app does"). The notifications themselves stay until the list that shows
     * them is on screen.
     */
    override fun onStart() {
        super.onStart()
        incomingNotificationsClearer.forgetAlerts()
    }

    /**
     * A notification tap reaching the running activity (docs/protocols/push.md). Only a tap with
     * this process's routing token brings forward the list it asks for, the chat list or the
     * Whistles tab; while the app is locked the login screen stays on top, and the list follows the
     * PIN. Any other intent is a plain launch, which changes nothing here. A tap that starts the
     * activity anew is handed over in [onCreate].
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        notificationRouteHandler.handle(intent)
    }

    /**
     * Blocks screenshots, screen recording and the recents-screen thumbnail while the "Screen
     * security" switch is on, which it is until the user turns it off, in every build.
     *
     * Threat model
     * - Asset: whatever is on screen — conversation contents, contact DIDs, the QR invitation
     *   payload, the PIN pad.
     * - Threat actor: any other app on the device that can capture the screen (an accessibility
     *   or MediaProjection-abusing app, a screenshot-syncing OEM assistant), plus anyone who
     *   picks up the unlocked handset and opens the recents switcher.
     * - Attack vector: the system writes a snapshot of the top Activity to disk for the recents
     *   thumbnail, and any MediaProjection grant streams the live window. Neither needs the
     *   app's cooperation.
     * - Severity: MEDIUM-HIGH (OWASP MASVS-PLATFORM-3 / CWE-200 Exposure of Sensitive
     *   Information to an Unauthorized Actor).
     *
     * FLAG_SECURE is the single control that covers screenshots, screen recording, the recents
     * thumbnail and non-secure external displays in one go. The choice sits in the Keystore-backed
     * preferences, which open before the PIN, so it is read here before the first frame; a later
     * change reaches the window through the flow, without recreating the activity. A view-once
     * item, the PIN pad and the other [ProtectedSurface]s keep the flag on whatever the switch says
     * (see `secureWhileViewed`), and the recents thumbnail is off always.
     */
    private fun applyScreenCaptureProtection() {
        val screenSecurity = observeScreenSecurity()
        window.applyScreenSecurity(screenSecurity.value)
        window.excludeFromAutofill()
        hideRecentsThumbnail()
        lifecycleScope.launch { screenSecurity.collect(window::applyScreenSecurity) }
    }
}
