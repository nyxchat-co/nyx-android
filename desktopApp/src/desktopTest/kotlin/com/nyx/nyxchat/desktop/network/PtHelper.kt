package com.nyx.nyxchat.desktop.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/** A stand-in for the app in [ProcessBridgeTransportsTest]: it starts the child, tells its pid and ends without running a single shutdown hook. */
fun main() {
    val transports = ProcessBridgeTransports(NaviaNatives(), Dispatchers.IO)
    runBlocking { transports.start("snowflake") }
    println(ProcessHandle.current().children().map { it.pid() }.findFirst().get())
    Runtime.getRuntime().halt(0)
}
