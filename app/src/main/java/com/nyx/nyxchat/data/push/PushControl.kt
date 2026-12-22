package com.nyx.nyxchat.data.push

import com.nyx.nyxchat.data.websocket.control.MediatorControlClient
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.MediatorFeature
import org.json.JSONObject
import javax.inject.Inject

/**
 * The mediator's control plane as the push registrar uses it (`docs/protocols/push.md`, "Registration"): the
 * current connection's `push/1`, and one push frame sent and answered. A seam over
 * [MediatorControlClient], so the registrar's state machine is tested against every
 * [ControlResult] without a socket.
 */
interface PushControl {
    /** True when the current connection's session lists `push/1`. */
    fun listsPush(): Boolean

    /** True when the current connection's session lists `unifiedpush/1`, which `push/1` comes with. */
    fun listsUnifiedPush(): Boolean

    /** True when the current connection's session lists `call/2`, without which the mediator refuses a `ring` wake. */
    fun listsCall(): Boolean

    /**
     * The mediator's VAPID public key (base64url) in the current connection's session, or null when
     * it lists no `unifiedpush/1`.
     */
    fun vapidKey(): String?

    /**
     * Sends a frame of [type] with the body [members] (and the connection's `session`) under [id],
     * only on a connection that lists `push/1`, and with [unifiedPush] only on one that lists
     * `unifiedpush/1` too, and waits for its answer.
     */
    suspend fun send(type: String, members: JSONObject, id: String, unifiedPush: Boolean = false): ControlResult
}

/**
 * [PushControl] over [MediatorControlClient], which packs on an open Navia only and never opens
 * it, checks the lock deadline first, and sends nothing without `push/1` on the connection.
 */
class MediatorPushControl
@Inject
constructor(
    private val client: MediatorControlClient,
) : PushControl {
    override fun listsPush(): Boolean = client.lists(MediatorFeature.PUSH)

    override fun listsUnifiedPush(): Boolean = client.lists(MediatorFeature.UNIFIED_PUSH)

    override fun listsCall(): Boolean = client.lists(MediatorFeature.CALL)

    override fun vapidKey(): String? = client.vapidKey()

    override suspend fun send(type: String, members: JSONObject, id: String, unifiedPush: Boolean): ControlResult {
        val requires = if (unifiedPush) setOf(MediatorFeature.PUSH, MediatorFeature.UNIFIED_PUSH) else setOf(MediatorFeature.PUSH)
        return client.request(type = type, requires = requires, members = members, id = id)
    }
}
