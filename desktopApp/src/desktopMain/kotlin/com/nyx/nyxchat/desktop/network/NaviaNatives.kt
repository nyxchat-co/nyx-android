package com.nyx.nyxchat.desktop.network

import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Where the bundled navia libraries and `nyx-pt` are: the directory JNA loads from. */
@Singleton
class NaviaNatives internal constructor(val directory: File, windows: Boolean) {
    @Inject
    constructor() : this(
        File(requireNotNull(System.getProperty("jna.library.path")) { "jna.library.path is not set" }),
        requireNotNull(System.getProperty("os.name")).startsWith("Windows"),
    )

    val ptBinary = File(directory, if (windows) "nyx-pt.exe" else "nyx-pt")
}
