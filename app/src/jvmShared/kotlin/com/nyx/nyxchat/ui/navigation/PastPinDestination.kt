package com.nyx.nyxchat.ui.navigation

import androidx.compose.animation.AnimatedContentScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.navigation.NamedNavArgument
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable

/** Whether the app is locked, for the [pastPin] destinations of a graph that can outlive the lock. */
val LocalAppLocked = staticCompositionLocalOf { false }

/**
 * A destination past the PIN: it draws nothing while [LocalAppLocked] says the app is locked.
 *
 * An activity recreated after the lock restores its back stack and draws the screen on top of it
 * once before [applyNavigationEvents] can put the login screen there. That one frame showed a chat
 * past the PIN, and its effects read a database whose key was gone.
 */
fun NavGraphBuilder.pastPin(
    route: String,
    arguments: List<NamedNavArgument> = emptyList(),
    content: @Composable AnimatedContentScope.(NavBackStackEntry) -> Unit,
) = composable(route, arguments) { entry -> if (!LocalAppLocked.current) content(entry) }
