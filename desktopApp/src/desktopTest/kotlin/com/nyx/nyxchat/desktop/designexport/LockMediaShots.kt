@file:OptIn(ExperimentalTestApi::class)

package com.nyx.nyxchat.desktop.designexport

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SkikoComposeUiTest
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.nyx.nyxchat.desktop.MacTitleBarHeight
import com.nyx.nyxchat.desktop.di.DesktopComponent
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.chat.DroppedMedia
import com.nyx.nyxchat.ui.chat.LocalDragOver
import com.nyx.nyxchat.ui.chat.LocalDroppedMedia
import com.nyx.nyxchat.ui.components.InfoModal
import com.nyx.nyxchat.ui.login.LockWindow
import com.nyx.nyxchat.ui.login.LockWindowContent
import com.nyx.nyxchat.ui.login.LogInUiState
import com.nyx.nyxchat.ui.navigation.NavigationHandlerImpl
import com.nyx.nyxchat.ui.setup.LocalSetupTopInset
import com.nyx.nyxchat.ui.setup.SetupWindowHeight
import com.nyx.nyxchat.ui.setup.SetupWindowWidth
import java.awt.Color
import java.awt.GradientPaint
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow

private const val LOCK = "com.nyx.nyxchat.ui.login.LockWindow"

/** A screen of the small window, under the room the window buttons of macOS take. */
internal fun smallWindowShot(component: DesktopComponent, shot: Shot, content: @Composable () -> Unit) =
    capture(shot, heightDp = SetupWindowHeight.value.toInt(), widthDp = SetupWindowWidth.value.toInt()) { mode ->
        Stage(component, mode) { CompositionLocalProvider(LocalSetupTopInset provides MacTitleBarHeight, content = content) }
    }

internal fun lockShots(component: DesktopComponent) {
    smallWindowShot(component, Shot("lock", "lock-screen", "default", LOCK, "Shown whenever the app starts or locks: six boxes for the PIN, typed on the keyboard.")) { LockWindow(NavigationHandlerImpl()) }
    val pad = LogInUiState(showPinInput = true)
    listOf(
        Triple("typed", "123", pad),
        Triple("wrong", "", pad.copy(showError = true, errorMessage = "Wrong PIN · 3 tries left")),
        Triple("wait", "", pad.copy(isLockedOut = true, lockoutSeconds = 276)),
        Triple("warning", "", pad.copy(showWrongPinModal = true)),
    ).forEach { (state, pin, ui) ->
        smallWindowShot(component, Shot("lock", "lock-screen", state, LOCK, "The lock screen: $state.")) { LockWindowContent(ui, "Good afternoon", pin, {}, {}, {}) }
    }
}

internal fun mediaShots(world: World) {
    val component = world.component
    val chat = Destinations.chatRoute(Fake.alexChat)
    val media = Destinations.conversationMediaRoute(Fake.alexChat)
    val page = "com.nyx.nyxchat.ui.media.ConversationMediaScreen"
    for ((state, tab) in listOf("grid" to null, "links" to "Links", "files" to "Files")) {
        capture(Shot("media", "media-page", state, page, "Media, links and files of a chat in the pane: $state."), act = {
            tab?.let { onNodeWithText(it).performClick() }
        }) { mode -> ShellStage(component, mode, media) }
    }

    val viewer = "com.nyx.nyxchat.ui.attachmentviewer.AttachmentViewerScreen"
    fun viewerShot(state: String, id: String, description: String, act: SkikoComposeUiTest.() -> Unit = {}) =
        capture(Shot("media", "viewer", state, viewer, description), act = { act() }) { mode ->
            ShellStage(component, mode, Destinations.attachmentViewerRoute(Fake.alexChat, id, false))
        }
    viewerShot("photo-waiting", "att-album-1", "A picture over the whole window, not yet downloaded: its thumbnail, the others under it.")
    viewerShot("video-waiting", "att-video", "A video over the whole window, not yet downloaded.")
    viewerShot("menu", "att-album-1", "The viewer's menu under its button.") { onNodeWithContentDescription("More options").performClick() }

    val dropped = MutableSharedFlow<DroppedMedia>(extraBufferCapacity = 1)
    capture(Shot("media", "send-window", "photos", "com.nyx.nyxchat.ui.chat.ChatScreen", "Pictures dropped on a chat, before they are sent."), act = {
        dropped.tryEmit(DroppedMedia(pictures(world.root), emptyList()))
        settle()
    }) { mode -> CompositionLocalProvider(LocalDroppedMedia provides dropped) { ShellStage(component, mode, chat) } }

    capture(Shot("media", "drop", "over", "com.nyx.nyxchat.ui.chat.ChatScreen", "Files held over the window: where they would go.")) { mode ->
        CompositionLocalProvider(LocalDragOver provides remember { MutableStateFlow(true) }) { ShellStage(component, mode, chat) }
    }
    capture(Shot("media", "view-once", "closed", viewer, "Why a view-once item stays closed on a computer.")) { mode ->
        Stage(component, mode) {
            PaneHost(chat)
            InfoModal(
                isVisible = true,
                title = "Open it on your phone",
                message = "A view-once item stays closed here, because this window cannot keep it out of screenshots and recordings.",
                primaryButtonText = "OK",
                onPrimaryClick = {},
                onDismiss = {},
            )
        }
    }
}

/** Three small pictures to drop, as their `file:` URIs. */
private fun pictures(root: File): List<String> = listOf(Color(0x506070) to Color(0x90A0B0), Color(0x607060) to Color(0xB0503A), Color(0x304050) to Color(0xD8C89A))
    .mapIndexed { index, (from, to) ->
        val image = BufferedImage(960, 640, BufferedImage.TYPE_INT_RGB)
        val graphics = image.createGraphics()
        graphics.paint = GradientPaint(0f, 0f, from, 960f, 640f, to)
        graphics.fillRect(0, 0, 960, 640)
        graphics.dispose()
        File(root, "drop-$index.jpg").also { ImageIO.write(image, "jpg", it) }.toURI().toString()
    }
