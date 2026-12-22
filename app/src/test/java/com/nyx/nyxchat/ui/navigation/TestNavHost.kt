package com.nyx.nyxchat.ui.navigation

import android.content.Context
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.composable
import androidx.navigation.createGraph
import androidx.navigation.navArgument
import com.nyx.nyxchat.ui.Destinations

/**
 * A real [NavHostController] over the app's routes, built the way `rememberNavController` and
 * `MainNavigation`'s `NavHost` build theirs, with no screen drawn. [startDestination] is the one
 * `NavigationViewModel` picks: LOGIN for a set-up install, WELCOME for a fresh one.
 */
internal fun testNavController(context: Context, startDestination: String): NavHostController = NavHostController(context).apply {
    navigatorProvider.addNavigator(ComposeNavigator())
    graph = createGraph(startDestination = startDestination) {
        listOf(
            Destinations.WELCOME,
            Destinations.PIN_CODE_SET_UP,
            Destinations.APPEARANCE_SETUP,
            Destinations.BIOMETRICS,
            Destinations.ABOUT_YOU,
            Destinations.LOGIN,
            Destinations.HOME,
            Destinations.NEW_CONTACT,
        ).forEach { route -> composable(route) { } }
        composable(
            route = Destinations.CHAT_ROUTE_WITH_MESSAGE,
            arguments = listOf(
                navArgument("conversationId") { type = NavType.StringType },
                navArgument("messageId") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
            ),
        ) { }
    }
}

/**
 * The screens on the back stack, bottom first: the ones the `NavHost` draws and its Back handler
 * counts. System Back stays in the app only while this holds more than one.
 */
internal val NavHostController.screenRoutes: List<String?>
    get() = navigatorProvider.getNavigator(ComposeNavigator::class.java).backStack.value.map { it.destination.route }
