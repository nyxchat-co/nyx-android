package com.nyx.nyxchat.domain.devices

import java.io.File

/** What the device says of itself in a link code. */
interface LinkDevice {
    fun name(): String

    fun platform(): String

    fun cacheDirectory(): File
}
