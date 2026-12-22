package com.nyx.nyxchat.data.attachments.decode

/** Started by [DecodeChildLauncherTest] in place of a decode child that waits: reads its input to the end, then says so and exits. */
fun main() {
    System.`in`.readAllBytes()
    println("eof")
}
