package com.nyx.nyxchat.ui.components

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

@Suppress("UNUSED_PARAMETER")
@Composable
fun ScrollbarOverlay(state: LazyListState, modifier: Modifier = Modifier, content: @Composable () -> Unit) = Box(modifier, propagateMinConstraints = true) { content() }

@Suppress("UNUSED_PARAMETER")
@Composable
fun ScrollbarOverlay(state: ScrollState, modifier: Modifier = Modifier, content: @Composable () -> Unit) = Box(modifier, propagateMinConstraints = true) { content() }
