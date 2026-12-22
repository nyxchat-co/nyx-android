package com.nyx.nyxchat.ui.welcome

import androidx.compose.ui.unit.dp
import com.nyx.nyxchat.ui.welcome.components.fittedCarouselHeight
import org.junit.Assert.assertEquals
import org.junit.Test

class SecurityFeatureCarouselTest {

    @Test
    fun `should fit as many whole items as the room holds, three at least`() {
        listOf(0.dp to 216.dp, 291.dp to 216.dp, 292.dp to 292.dp, 500.dp to 444.dp, 2000.dp to 748.dp)
            .forEach { (room, height) -> assertEquals("room $room", height, fittedCarouselHeight(room)) }
    }
}
