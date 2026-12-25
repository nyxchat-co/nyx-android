package com.nyx.nyxchat.data.gcall

import com.nyx.nyxchat.data.attachments.crypto.Hkdf
import com.nyx.nyxchat.data.call.CallDevices
import com.nyx.nyxchat.data.call.CallSignalSender
import com.nyx.nyxchat.data.local.database.dao.GroupMemberDao
import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.gcall.GroupCallRepository
import com.nyx.nyxchat.domain.gcall.GroupCallRules
import com.nyx.nyxchat.domain.gcall.GroupCallStatus
import com.nyx.nyxchat.domain.storage.StorageClock
import com.nyx.nyxchat.utils.Base64Url
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The token that rings a member's DID for a group call (`docs/protocols/group-calls.md`, "Ring wake"): HKDF-SHA256 of the ring key
 * that DID handed us, empty salt, info `navia/gcall-ring/2` followed by the DID, 32 bytes. The key goes only to the current
 * members and changes when one leaves; the DID advertises the token's call verifier as its `call_auth`.
 */
internal object GroupRingToken {
    private const val INFO = "navia/gcall-ring/2"
    private const val INFO_VERIFIER = "navia/call-verifier/1"

    fun of(ringKey: ByteArray, did: String): ByteArray = Hkdf.expand(Hkdf.extract(ByteArray(0), ringKey), (INFO + did).toByteArray(Charsets.UTF_8), 32)

    /** What [did] advertises as its `call_auth`, so the mediator takes a ring that carries the token and no other. */
    fun verifierOf(ringKey: ByteArray, did: String): String =
        Base64Url.encode(MessageDigest.getInstance("SHA-256").digest(INFO_VERIFIER.toByteArray(Charsets.UTF_8) + of(ringKey, did)))
}

/** What the control outbox tells once a member's `gcall-start` was taken by the mediator. */
fun interface GroupStartRings {
    fun started(groupId: String, callId: String, ourRoot: String, recipient: String, queuedAt: Long)

    companion object {
        val None = GroupStartRings { _, _, _, _, _ -> }
    }
}

/**
 * Rings each member whose `gcall-start` went out, so a phone whose app sleeps is woken as by a one-to-one ring
 * (`docs/protocols/group-calls.md`, "Ring wake"): only in a group of at most [GroupCallRules.RING_MAX_MEMBERS] members, for a
 * start queued at most [GroupCallRules.RING_MAX_AGE_MS] ago and a call still live here, never to a device of our own, only to a
 * DID that handed us its ring key, and only for what is left of the 45 s.
 */
@Singleton
class GroupRingSender internal constructor(
    private val memberCount: suspend (String) -> Int,
    private val rootOf: suspend (String) -> String,
    private val isLive: suspend (callId: String) -> Boolean,
    private val ringKeyOf: suspend (groupId: String, did: String) -> ByteArray?,
    private val ring: suspend (groupId: String, callId: String, ourRoot: String, to: String, token: ByteArray, ttlS: Long) -> Boolean,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
) : GroupStartRings {

    @Inject
    constructor(
        members: GroupMemberDao,
        devices: dagger.Lazy<CallDevices>,
        calls: dagger.Lazy<GroupCallRepository>,
        signals: dagger.Lazy<CallSignalSender>,
        @ApplicationScope scope: CoroutineScope,
        clock: StorageClock,
    ) : this(
        memberCount = members::getMemberCount,
        rootOf = { devices.get().rootOf(it) },
        isLive = { calls.get().get(it)?.status == GroupCallStatus.LIVE },
        ringKeyOf = { groupId, did -> calls.get().ringKeyOf(groupId, did) },
        ring = { groupId, callId, ourRoot, to, token, ttlS -> signals.get().ringGroup(groupId, callId, ourRoot, to, token, ttlS) },
        scope = scope,
        clock = clock::nowMillis,
    )

    override fun started(groupId: String, callId: String, ourRoot: String, recipient: String, queuedAt: Long) {
        if (clock() - queuedAt > GroupCallRules.RING_MAX_AGE_MS) return
        scope.launch {
            try {
                if (memberCount(groupId) > GroupCallRules.RING_MAX_MEMBERS || rootOf(recipient) == rootOf(ourRoot) || !isLive(callId)) return@launch
                val ringKey = ringKeyOf(groupId, recipient) ?: return@launch
                // The ring lasts what is left of the start's 45 s, read after the lookups above
                val ttlS = (GroupCallRules.RING_MAX_AGE_MS - (clock() - queuedAt)).coerceAtLeast(0) / 1_000
                if (ttlS == 0L) return@launch
                if (!ring(groupId, callId, ourRoot, recipient, GroupRingToken.of(ringKey, recipient), ttlS)) Logger.d(TAG, "Group ring not taken")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Group ring not sent (${e.javaClass.simpleName})")
            }
        }
    }

    private companion object {
        const val TAG = "GroupRing"
    }
}
