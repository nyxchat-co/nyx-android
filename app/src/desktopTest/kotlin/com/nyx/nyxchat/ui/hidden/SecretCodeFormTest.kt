package com.nyx.nyxchat.ui.hidden

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.runComposeUiTest
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class SecretCodeFormTest {

    // A screen of a navigation graph owns view models that a computer cannot make by itself
    @Test
    fun `the form opens on a screen of a navigation graph`() = runComposeUiTest {
        setContent {
            MyApplicationTheme {
                NavHost(rememberNavController(), startDestination = "code") {
                    composable("code") { SecretCodeForm(error = null, onSubmit = { _, _ -> }) }
                }
            }
        }

        onNodeWithText("Save").assertExists()
    }
}
