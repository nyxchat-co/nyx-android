package com.nyx.nyxchat.data.call

import com.nyx.nyxchat.domain.call.CallRoute
import com.nyx.nyxchat.domain.call.CallRoute.BLUETOOTH
import com.nyx.nyxchat.domain.call.CallRoute.EARPIECE
import com.nyx.nyxchat.domain.call.CallRoute.SPEAKER
import com.nyx.nyxchat.domain.call.CallRoute.WIRED
import org.junit.Assert.assertEquals
import org.junit.Test

class GroupStartRouteTest {
    @Test
    fun `a group call starts on the loudspeaker unless a headset is connected`() {
        listOf<Pair<List<CallRoute>, CallRoute?>>(
            listOf(EARPIECE, SPEAKER) to SPEAKER,
            listOf(EARPIECE, SPEAKER, BLUETOOTH) to null,
            listOf(SPEAKER, WIRED) to null,
            listOf(EARPIECE) to null,
        ).forEach { (available, start) -> assertEquals(available.toString(), start, groupStartRoute(available)) }
    }
}
