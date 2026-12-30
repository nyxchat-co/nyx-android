package com.nyx.nyxchat.ui.theme

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font

val BricolageGrotesque =
    FontFamily(
        Font("res/font/bricolage_grotesque_regular.ttf", FontWeight.Normal),
        Font("res/font/bricolage_grotesque_medium.ttf", FontWeight.Medium),
    )

/** The phone's font without its one-colour pictographs, which would hide the system's emoji (`scripts/fonts/inter_desktop.py`). */
val Inter =
    FontFamily(
        Font("font/inter_desktop.ttf", FontWeight.Normal),
    )
