package com.nyx.nyxchat.ui.chat

import com.nyx.nyxchat.domain.whistle.usecase.WhistleThreadLinkUseCase
import kotlinx.coroutines.flow.flowOf
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

/** A whistle link use case whose link works: no notice, and a pin and unpin that do nothing. */
internal fun idleWhistleLinks(): WhistleThreadLinkUseCase = mock<WhistleThreadLinkUseCase>().also {
    whenever(it.notice(any())).thenReturn(flowOf(null))
}
