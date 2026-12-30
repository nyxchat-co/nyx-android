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
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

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
    fun verifierOf(ringKey: ByteArray, did: String): String = Base64Url.encode(MessageDigest.getInstance("SHA-256").digest(INFO_VERIFIER.toByteArray(Charsets.UTF_8) + of(ringKey, did)))
}

/** What the control outbox tells of the calls this phone started. */
fun interface GroupStartRings {
    /** The mediator took the `gcall-start` to [recipient]. */
    fun started(groupId: String, callId: String, ourRoot: String, recipient: String, queuedAt: Long)

    /** The call ended with nobody else in it. */
    fun ended(callId: String) = Unit

    companion object {
        val None = GroupStartRings { _, _, _, _, _ -> }
    }
}

/**
 * Rings each member whose `gcall-start` went out, so a phone whose app sleeps is woken as by a one-to-one ring
 * (`docs/protocols/group-calls.md`, "Ring wake"): only in a group of at most [GroupCallRules.RING_MAX_MEMBERS] members, for a
 * start queued at most [GroupCallRules.RING_MAX_AGE_MS] ago and a call still live here, never to a device of our own, only to a
 * DID that handed us its ring key, and only for what is left of the 45 s. A call that ends while its rings last cancels them, unless
 * a later call of the group is live: the mediator holds one ring for each token, whoever sent it, so that would cancel the later ring.
 *
 * Each ring and each cancel leaves after a wait of its own, so the members' phones are not woken at one moment, which would show
 * the push service that they belong together.
 */
@Singleton
class GroupRingSender internal constructor(
    private val memberCount: suspend (String) -> Int,
    private val rootOf: suspend (String) -> String,
    private val isLive: suspend (callId: String) -> Boolean,
    private val laterLive: suspend (groupId: String, callId: String, sinceMs: Long) -> Boolean,
    private val ringKeyOf: suspend (groupId: String, did: String) -> ByteArray?,
    private val ring: suspend (Ring, ttlS: Long) -> Boolean,
    private val cancel: suspend (Ring, wanted: suspend () -> Boolean) -> Unit,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val spreadMs: () -> Long = { Random.nextLong(GroupCallRules.RING_SPREAD_MAX_MS + 1) },
) : GroupStartRings {

    /** One member's ring: [token] is what the mediator takes it and its cancel for. */
    class Ring(val groupId: String, val callId: String, val ourRoot: String, val to: String, val token: ByteArray)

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
        laterLive = { groupId, callId, sinceMs -> calls.get().hasLaterLive(groupId, callId, sinceMs) },
        ringKeyOf = { groupId, did -> calls.get().ringKeyOf(groupId, did) },
        ring = { ring, ttlS -> signals.get().ringGroup(ring, ttlS) },
        cancel = { ring, wanted -> signals.get().cancelGroupRing(ring, wanted) },
        scope = scope,
        clock = clock::nowMillis,
    )

    /** The rings the mediator took, by call, with the time each start was queued. */
    private val rung = ConcurrentHashMap<String, ConcurrentLinkedQueue<Pair<Ring, Long>>>()
    private val over = ConcurrentHashMap.newKeySet<String>()

    /** The rings and cancels on their way, by call. */
    private val underWay = ConcurrentHashMap<String, ConcurrentLinkedQueue<Job>>()

    override fun started(groupId: String, callId: String, ourRoot: String, recipient: String, queuedAt: Long) {
        if (clock() - queuedAt > GroupCallRules.RING_MAX_AGE_MS) return
        guarded(callId) {
            delay(spreadMs())
            // The size alone: our own mute or hiding of the chat says nothing about the member's ring
            val fits = GroupCallRules.rings(mutedUntil = null, hidden = false, members = memberCount(groupId), now = clock())
            if (!fits || rootOf(recipient) == rootOf(ourRoot) || !rings(callId)) return@guarded
            val ringKey = ringKeyOf(groupId, recipient) ?: return@guarded
            // The ring lasts what is left of the start's 45 s, read after the lookups above
            val ttlS = (GroupCallRules.RING_MAX_AGE_MS - (clock() - queuedAt)).coerceAtLeast(0) / 1_000
            if (ttlS == 0L) return@guarded
            val ring = Ring(groupId, callId, ourRoot, recipient, GroupRingToken.of(ringKey, recipient))
            if (!ring(ring, ttlS)) {
                Logger.d(TAG, "Group ring not taken")
                return@guarded
            }
            rung.computeIfAbsent(callId) { ConcurrentLinkedQueue() } += ring to queuedAt
            // An end that came while the ring was on its way did not find it
            if (!rings(callId)) cancelRings(callId)
        }
    }

    override fun ended(callId: String) {
        over += callId
        cancelRings(callId)
    }

    /** Returns once the cancels of [callId] are done, those of its rings that were still on their way too. */
    suspend fun awaitCancels(callId: String) {
        while (true) (underWay[callId]?.poll() ?: break).join()
        underWay -= callId
    }

    private suspend fun rings(callId: String) = callId !in over && isLive(callId)

    private fun cancelRings(callId: String) = rung.remove(callId).orEmpty().forEach { (ring, queuedAt) ->
        guarded(callId) {
            delay(spreadMs())
            cancel(ring) { clock() - queuedAt <= GroupCallRules.RING_MAX_AGE_MS && !laterLive(ring.groupId, callId, queuedAt) }
        }
    }

    private fun guarded(callId: String, work: suspend () -> Unit) {
        underWay.computeIfAbsent(callId) { ConcurrentLinkedQueue() } += scope.launch {
            try {
                work()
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
