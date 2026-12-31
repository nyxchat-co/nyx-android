package com.nyx.nyxchat.ui.toroffer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.tor.model.StandardOffer
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.LocalModalLook
import com.nyx.nyxchat.ui.components.WindowActions
import com.nyx.nyxchat.ui.settings.components.SettingsDefaults
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The sheet of the offer of Standard, while there is one. Compose it only past the PIN: it leaves with the screen it stands on. */
@Composable
fun StandardOfferHost(viewModel: StandardOfferViewModel = hiltViewModel()) {
    val offer by viewModel.offer.collectAsStateWithLifecycle()
    offer?.let {
        StandardOfferSheet(
            offer = it,
            onKeepWaiting = viewModel::onKeepWaiting,
            onSwitch = viewModel::onSwitchToStandard,
            onOpenSettings = viewModel::onOpenSettings,
        )
    }
}

/**
 * "Can't connect privately": waiting is the default, and a tap beside the sheet waits too. Only an
 * offer that [StandardOffer.canSwitch] says what Standard shows and has the button for it.
 *
 * It comes up unasked, perhaps under a finger that is typing, so for its first second nothing on it
 * or beside it does anything: a touch, an accessibility service, Enter and Back alike. Each time it
 * comes up is a first second, and each time it is back in front of what lay over it.
 */
@Composable
internal fun StandardOfferSheet(
    offer: StandardOffer,
    onKeepWaiting: () -> Unit,
    onSwitch: () -> Unit,
    onOpenSettings: () -> Unit,
    // Read inside the sheet: its window is the one a dialog over it takes the focus from
    windowFocused: @Composable () -> Boolean = { LocalWindowInfo.current.isWindowFocused },
) {
    // Held here and not in what a button calls, so every way of pressing it goes through it, and the buttons look the same
    var armed by remember { mutableStateOf(false) }
    val keepWaiting: () -> Unit = { if (armed) onKeepWaiting() }
    val switchToStandard: () -> Unit = { if (armed) onSwitch() }
    val openSettings: () -> Unit = { if (armed) onOpenSettings() }
    BottomSheetModal(title = stringResource(R.string.tor_offer_title), onDismiss = keepWaiting) {
        ArmedWhileInFront(windowFocused()) { armed = it }
        val window = LocalModalLook.current.isWindow
        val wait = stringResource(R.string.tor_offer_wait)
        val switch = stringResource(R.string.tor_offer_switch)
        val settings = stringResource(if (offer.level.maxAnonymity) R.string.tor_offer_privacy_settings else R.string.tor_banner_action)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Dimensions.spacingSmall),
            verticalArrangement = Arrangement.spacedBy(Dimensions.textGap),
        ) {
            Paragraph(stringResource(R.string.tor_offer_body))
            if (offer.canSwitch) Paragraph(stringResource(R.string.tor_offer_switch_body))
            if (offer.linked) Paragraph(stringResource(R.string.tor_offer_main_device))
            if (window) {
                WindowActions(Modifier.padding(top = Dimensions.spacingMedium)) {
                    FlatButton(text = settings, onClick = openSettings, size = ButtonSize.Window)
                    if (offer.canSwitch) FlatButton(text = switch, onClick = switchToStandard, size = ButtonSize.Window)
                    GlassButton(text = wait, onClick = keepWaiting, size = ButtonSize.Window, icon = null)
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(top = Dimensions.sectionGap - Dimensions.textGap),
                    verticalArrangement = Arrangement.spacedBy(Dimensions.buttonGap),
                ) {
                    GlassButton(text = wait, onClick = keepWaiting, fillMaxWidth = true, icon = null, size = ButtonSize.Medium, fitOneLine = true)
                    if (offer.canSwitch) FlatButton(text = switch, onClick = switchToStandard, fillMaxWidth = true, size = ButtonSize.Medium, fitOneLine = true)
                    FlatButton(text = settings, onClick = openSettings, fillMaxWidth = true, size = ButtonSize.Medium, fitOneLine = true)
                }
            }
        }
    }
}

/**
 * [onArmed] hears true a second after the sheet comes to the front, and false as soon as it leaves it: a dialog over it
 * takes the focus, a call screen or the phone's lock the resume. A window that gets its focus late, or never, arms a
 * second after whichever came last.
 */
@Composable
private fun ArmedWhileInFront(focused: Boolean, onArmed: (Boolean) -> Unit) {
    val scope = rememberCoroutineScope()
    LifecycleResumeEffect(focused) {
        val arming = scope.launch {
            delay(ARMED_AFTER_MS)
            onArmed(true)
        }
        onPauseOrDispose {
            arming.cancel()
            onArmed(false)
        }
    }
}

private const val ARMED_AFTER_MS = 1_000L

@Composable
private fun Paragraph(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = SettingsDefaults.SECONDARY_ALPHA),
    )
}
