package com.nyx.nyxchat.data.push

import com.nyx.nyxchat.data.call.RingWakeHandler
import org.mockito.kotlin.mock

/** A ring hook for wake handler tests that send no ring. */
internal fun noRing(): RingWakeHandler = mock()
