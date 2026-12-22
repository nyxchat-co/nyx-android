package com.nyx.nyxchat.ui.chat

/** Where the composer's voice recording is: held under a finger, locked hands-free, or paused while locked. */
enum class VoiceCapture {
    IDLE,
    HELD,
    LOCKED,
    PAUSED,
    ;

    /** What [event] leaves this as; an event that does not apply here leaves it as it is. */
    fun after(event: VoiceEvent): VoiceCapture = when (event) {
        VoiceEvent.PRESS -> if (this == IDLE) HELD else this
        VoiceEvent.LOCK -> if (this == HELD) LOCKED else this
        VoiceEvent.PAUSE -> if (this == LOCKED) PAUSED else this
        VoiceEvent.RESUME -> if (this == PAUSED) LOCKED else this
        VoiceEvent.END -> IDLE
    }
}

enum class VoiceEvent {
    PRESS,
    LOCK,
    PAUSE,
    RESUME,

    /** The note was kept, sent or deleted, or the recording was taken away. */
    END,
}
