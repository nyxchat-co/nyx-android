package com.nyx.nyxchat.ui.call

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.nyx.nyxchat.domain.model.ThemeMode
import com.nyx.nyxchat.domain.security.usecase.ObserveScreenSecurityUseCase
import com.nyx.nyxchat.ui.components.ModalHazeWindow
import com.nyx.nyxchat.ui.security.LocalScreenSecurity
import com.nyx.nyxchat.ui.security.applyScreenSecurity
import com.nyx.nyxchat.ui.security.excludeFromAutofill
import com.nyx.nyxchat.ui.security.hideRecentsThumbnail
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import com.nyx.nyxchat.ui.theme.applyWindowTheme
import com.nyx.nyxchat.ui.theme.nyxColorsFor
import kotlinx.coroutines.launch

/**
 * What the window of a call, 1:1 or group, is made of: dark, kept out of the recents' thumbnail and of autofill, `FLAG_SECURE` while
 * "Screen security" is on, and [content] on the theme's surface, blurred behind the modals it opens.
 */
internal fun ComponentActivity.setCallWindowContent(observeScreenSecurity: ObserveScreenSecurityUseCase, content: @Composable BoxScope.() -> Unit) {
    applyWindowTheme(nyxColorsFor(ThemeMode.DARK))
    window.applyScreenSecurity(observeScreenSecurity().value)
    window.excludeFromAutofill()
    hideRecentsThumbnail()
    lifecycleScope.launch { observeScreenSecurity().collect(window::applyScreenSecurity) }
    setContent {
        val screenSecurity by observeScreenSecurity().collectAsStateWithLifecycle()
        MyApplicationTheme(themeMode = ThemeMode.DARK) {
            CompositionLocalProvider(LocalScreenSecurity provides screenSecurity) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    ModalHazeWindow(content)
                }
            }
        }
    }
}
