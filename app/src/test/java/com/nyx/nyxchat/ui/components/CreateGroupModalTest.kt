package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import com.nyx.nyxchat.TestNyxChatApplication
import com.nyx.nyxchat.ui.ComposeSemanticsHost
import com.nyx.nyxchat.ui.theme.MyApplicationTheme
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The create-group sheet's two ways to create: the Create button and the keyboard's Done on the
 * name field. Done creates only when the button would, so a Done pressed while a create is running
 * cannot create the group a second time.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestNyxChatApplication::class)
class CreateGroupModalTest {

    @Test
    fun `should create the group on Done when a name is there and no create is running`() {
        var creates = 0
        sheet(groupName = "Projekat", isLoading = false, onCreate = { creates++ }).use { host ->
            host.imeAction(host.nameField())

            assertEquals(1, creates)
        }
    }

    @Test
    fun `should do nothing on Done while a create is running`() {
        var creates = 0
        sheet(groupName = "Projekat", isLoading = true, onCreate = { creates++ }).use { host ->
            host.imeAction(host.nameField())

            assertEquals(0, creates)
        }
    }

    @Test
    fun `should do nothing on Done without a name`() {
        var creates = 0
        sheet(groupName = " ", isLoading = false, onCreate = { creates++ }).use { host ->
            host.imeAction(host.nameField())

            assertEquals(0, creates)
        }
    }

    private fun sheet(groupName: String, isLoading: Boolean, onCreate: () -> Unit) = ComposeSemanticsHost {
        MyApplicationTheme {
            Column {
                CreateGroupModalContent(
                    groupName = groupName,
                    profileInitials = "PR",
                    pictureUri = null,
                    isLoading = isLoading,
                    error = null,
                    onGroupNameChange = {},
                    onPickPicture = {},
                    onCancel = {},
                    onCreate = onCreate,
                )
            }
        }
    }

    /** The name field: the one node the keyboard's action key acts on. */
    private fun ComposeSemanticsHost.nameField(): SemanticsNode = nodes().single { SemanticsActions.OnImeAction in it.config }
}
