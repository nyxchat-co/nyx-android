package com.nyx.nyxchat.ui.call

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The part of the window a call lies over. */
enum class UnderCall { NOTHING, PANE, WINDOW }

/** The call of a chat, as its row of the list tells it. */
data class CallRow(val conversationId: String, val connectedAtMs: Long)

/** Where the window has room for a call, and how much of it the person wants to see. */
@Stable
class CallPlace {
    /** The window of a signed-in account is shown, so a call shares it with the list and the pane. */
    var signedIn by mutableStateOf(false)

    /** The pane beside the list, in root coordinates; null in a narrow window, which a call fills. */
    var pane by mutableStateOf<Rect?>(null)

    /** What window buttons that lie over the content take from the start of its top. */
    var windowButtons by mutableStateOf(0.dp)

    /** Something else was opened while the call goes on, so the call is only a bar. */
    var aside by mutableStateOf(false)

    /** The call was asked to fill the whole window. */
    var filled by mutableStateOf(false)

    var row by mutableStateOf<CallRow?>(null)
    var covers by mutableStateOf(UnderCall.NOTHING)

    /** Without a signed-in window there is nothing to step aside for. */
    val isAside: Boolean get() = aside && signedIn

    /** A new call starts in front, in its pane. */
    fun reset() {
        aside = false
        filled = false
    }

    fun windowShown(windowButtons: Dp) {
        signedIn = true
        this.windowButtons = windowButtons
    }

    fun windowGone() {
        signedIn = false
        pane = null
        windowButtons = 0.dp
    }
}

val LocalCallPlace = staticCompositionLocalOf { CallPlace() }

/** Fills the pane, reports where it is, and keeps the keys and the screen reader out of it while a call lies over it. */
fun Modifier.callPane(place: CallPlace, alone: Boolean): Modifier = fillMaxSize()
    .onGloballyPositioned { place.pane = if (alone) null else it.boundsInRoot() }
    .underCall(place.covers == UnderCall.PANE)

/** What lies under a call takes no keys and says nothing to a screen reader. */
@OptIn(ExperimentalComposeUiApi::class)
fun Modifier.underCall(covered: Boolean): Modifier = if (covered) {
    focusProperties { onEnter = { cancelFocusChange() } }.focusGroup().clearAndSetSemantics {}
} else {
    this
}
