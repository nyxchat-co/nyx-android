package com.nyx.nyxchat.data.gcall

/** Which camera the group call shows. It starts on the front one with every call, whatever the last call left it on. */
internal class CameraFacing {
    var front = true
        private set

    fun flip() {
        front = !front
    }

    fun reset() {
        front = true
    }

    /** Shown as in a mirror: our own front camera, and the others' cameras, whose facing is not signalled. */
    fun mirrors(pid: String?): Boolean = pid != null || front
}
