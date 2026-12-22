package com.nyx.nyxchat.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.ClipEntry
import java.awt.datatransfer.StringSelection

@OptIn(ExperimentalComposeUiApi::class)
fun sensitiveClipEntry(text: String): ClipEntry = ClipEntry(StringSelection(text))

@Composable
fun SensitiveClipboardProvider(content: @Composable () -> Unit) = content()
