package com.nyx.nyxchat.ui.platform

import androidx.compose.ui.Modifier

/** A phone has no second button: what a long press opens is opened by the long press alone. */
@Suppress("UnusedReceiverParameter", "UNUSED_PARAMETER")
fun Modifier.onSecondaryClick(onClick: () -> Unit): Modifier = this
