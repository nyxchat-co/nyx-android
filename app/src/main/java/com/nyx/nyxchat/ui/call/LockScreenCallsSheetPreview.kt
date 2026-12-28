package com.nyx.nyxchat.ui.call

import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.nyx.nyxchat.domain.model.ThemeMode
import com.nyx.nyxchat.ui.theme.MyApplicationTheme

@Preview(name = "Dark")
@Preview(name = "Small, large text", widthDp = 320, heightDp = 480, fontScale = 2f)
@Preview(name = "Right to left", locale = "ar")
@Composable
private fun HiddenRingSheetPreview() {
    MyApplicationTheme { LockScreenCallsSheetContent(ringHidden = true, onOpen = {}, onDismiss = {}) }
}

@Preview(name = "Light")
@Composable
private fun HiddenRingSheetLightPreview() {
    MyApplicationTheme(themeMode = ThemeMode.LIGHT) { LockScreenCallsSheetContent(ringHidden = true, onOpen = {}, onDismiss = {}) }
}
