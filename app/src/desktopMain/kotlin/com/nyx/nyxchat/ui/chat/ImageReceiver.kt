package com.nyx.nyxchat.ui.chat

import androidx.compose.ui.Modifier

/** The window takes what is pasted or dropped, wherever the focus is. Compose for desktop has no `contentReceiver`: its node throws when it is made. */
@Suppress("UnusedReceiverParameter")
internal fun Modifier.receivesImages(onImagesReceived: (() -> List<ReceivedImage?>) -> Unit): Modifier = this
