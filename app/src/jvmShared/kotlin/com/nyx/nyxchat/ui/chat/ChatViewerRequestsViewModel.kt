package com.nyx.nyxchat.ui.chat

import androidx.lifecycle.ViewModel
import com.nyx.nyxchat.ui.attachmentviewer.ViewerChatRequests
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

/** Gives the chat screen the requests the attachment viewer leaves for it. */
@HiltViewModel
class ChatViewerRequestsViewModel @Inject constructor(val requests: ViewerChatRequests) : ViewModel()
