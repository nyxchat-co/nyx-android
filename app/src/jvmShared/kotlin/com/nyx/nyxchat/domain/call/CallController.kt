package com.nyx.nyxchat.domain.call

import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallState
import com.nyx.nyxchat.domain.model.AvatarRef
import kotlinx.coroutines.flow.StateFlow

/** Where the audio of a call goes (`docs/protocols/calls.md`, "On the device"). The platform's endpoint list decides which are offered. */
enum class CallRoute { EARPIECE, SPEAKER, BLUETOOTH, WIRED }

/** How well the call is doing, from the local `getStats` reading only; it is never sent to the peer. */
enum class CallQuality { GOOD, FAIR, POOR }

/** What the in-call screen shows and changes beside the state machine. */
data class CallControls(
    val muted: Boolean = false,
    val route: CallRoute? = null,
    val routes: Set<CallRoute> = emptySet(),
    val quality: CallQuality = CallQuality.GOOD,
)

/**
 * What a call surface (screen, notification, entry point) may do and observe. The one door from
 * `ui/` to the call layer; the app binds it to the runtime.
 */
interface CallController {
    val state: StateFlow<CallState>
    val controls: StateFlow<CallControls>

    /** The pictures of a video call. */
    val video: CallVideo

    /** The mediator session lists `call/1` and `ice-servers/1`: the only case in which a call can start. */
    val available: StateFlow<Boolean>

    suspend fun handle(event: CallEvent): Boolean

    /** Starts a call in [conversationId]; false when that chat cannot call. */
    suspend fun start(conversationId: String, media: CallMedia, warned: Boolean = false): Boolean

    /** [conversationId] is on a mailbox or the device uses Tor, so a call needs the person's IP warning first. */
    suspend fun needsWarning(conversationId: String): Boolean

    /** The display name of [conversationId]'s contact, for a named presentation only. */
    suspend fun peerName(conversationId: String): String?

    /** The picture the contact of [conversationId] set, or null when there is none. */
    suspend fun peerAvatar(conversationId: String): AvatarRef? = null

    fun setMuted(muted: Boolean)

    fun setRoute(route: CallRoute)

    /**
     * The call screen is visible, or gone. A ring it came up over, from the full-screen intent or a tap on a
     * ring that had no call service, now starts the service and its Telecom call, so a headset or a
     * car can answer, and the ring posted on its own goes (`docs/protocols/calls.md`, "On the device"). The ring that is still
     * going shows quietly while the screen is up, and rings from the notification again when it goes.
     */
    fun onScreenVisible(visible: Boolean)

    /** The call log is on screen: the "Missed call" notification has done its job. */
    fun clearMissedCall()
}
