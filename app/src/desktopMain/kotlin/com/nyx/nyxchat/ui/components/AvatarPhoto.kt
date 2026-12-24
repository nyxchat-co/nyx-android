package com.nyx.nyxchat.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect

@Composable
fun AvatarPhoto(model: Any?, contentDescription: String?, onSuccess: () -> Unit, onError: () -> Unit) {
    LaunchedEffect(model) { onError() }
}
