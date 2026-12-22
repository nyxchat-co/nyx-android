package com.nyx.nyxchat.ui.chat

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.content.ReceiveContentListener
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun rememberImageReceiver(onImagesReceived: ((() -> List<ReceivedImage?>) -> Unit)?): ReceiveContentListener = remember { ReceiveContentListener { it } }
