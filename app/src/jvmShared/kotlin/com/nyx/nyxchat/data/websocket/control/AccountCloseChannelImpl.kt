package com.nyx.nyxchat.data.websocket.control

import com.nyx.nyxchat.data.navia.MediatorAuthAdvertiser
import com.nyx.nyxchat.data.websocket.WebSocketManager
import com.nyx.nyxchat.domain.account.AccountCloseChannel
import com.nyx.nyxchat.domain.repository.WebSocketRepository
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [AccountCloseChannel] on the main socket: the `account-close` page as a control frame
 * ([MediatorControlClient.request]), with no feature check: the app relies on the mediator handling
 * `account-close`. A mediator that does not know the type ACKs it like any unknown one, so there
 * is no capability to read first.
 */
@Singleton
class AccountCloseChannelImpl @Inject constructor(
    private val control: MediatorControlClient,
    private val socket: WebSocketRepository,
    private val manager: dagger.Lazy<WebSocketManager>,
    private val advertiser: MediatorAuthAdvertiser,
) : AccountCloseChannel {
    override suspend fun connect(): Boolean {
        socket.connect()
        if (!socket.awaitConnected(CONNECT_WAIT_MS)) return false
        return withTimeoutOrNull(CONNECT_WAIT_MS) { control.connection.first { it?.session != null } } != null
    }

    override suspend fun sendPage(dids: List<String>, last: Boolean): Boolean {
        val members = JSONObject().put("dids", JSONArray(dids)).put("last", last)
        return control.request(TYPE_ACCOUNT_CLOSE, requires = emptySet(), members = members, timeoutMs = PAGE_TIMEOUT_MS) == ControlResult.Acked
    }

    override fun expectClose(expected: Boolean) {
        manager.get().expectClose(expected)
    }

    override fun stopAdvertising(stopped: Boolean) {
        advertiser.setStopped(stopped)
    }

    internal companion object {
        const val TYPE_ACCOUNT_CLOSE = "https://didcomm.org/navia/1.0/account-close"
        const val PAGE_TIMEOUT_MS = 30_000L
        private const val CONNECT_WAIT_MS = 30_000L
    }
}
