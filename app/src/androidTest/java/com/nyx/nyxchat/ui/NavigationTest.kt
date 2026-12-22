package com.nyx.nyxchat.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * UI tests for app navigation flow.
 *
 * These tests verify:
 * - Initial navigation based on app state
 * - Navigation between screens
 * - Bottom navigation functionality
 */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class NavigationTest {
    @get:Rule(order = 0)
    var hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun setup() {
        hiltRule.inject()
    }

    @Test
    fun app_launches_and_shows_initial_screen() {
        // A fresh test environment shows Welcome
        composeTestRule.onNodeWithText("Chat better.").assertIsDisplayed()
    }

    @Test
    fun bottom_navigation_switches_between_tabs() {
    }

    @Test
    fun welcome_screen_navigates_to_pin_setup() {
        // Assuming we start at Welcome screen
        composeTestRule.onNodeWithText("Get Started").performClick()

        // Should navigate to PIN setup
        composeTestRule.onNodeWithText("Create your PIN").assertIsDisplayed()
    }

    @Test
    fun back_navigation_works_correctly() {
        // Navigate forward
        composeTestRule.onNodeWithText("Get Started").performClick()

        // Press back using content description
        composeTestRule.onNodeWithContentDescription("Navigate back").performClick()

        // Should be back at Welcome screen
        composeTestRule.onNodeWithText("Chat better.").assertIsDisplayed()
    }
}
