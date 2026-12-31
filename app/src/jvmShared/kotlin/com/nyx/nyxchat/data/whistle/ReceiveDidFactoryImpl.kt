package com.nyx.nyxchat.data.whistle

import com.nyx.nyxchat.data.navia.NaviaManager
import com.nyx.nyxchat.data.wake.WakeLogScheduler
import com.nyx.nyxchat.data.wake.WakeTagStore
import com.nyx.nyxchat.di.IoDispatcher
import com.nyx.nyxchat.domain.pay.MarkKind
import com.nyx.nyxchat.domain.pay.PayFunding
import com.nyx.nyxchat.domain.tor.MaxAnonymityMode
import com.nyx.nyxchat.domain.websocket.MainSocketSettler
import com.nyx.nyxchat.domain.websocket.model.ControlResult
import com.nyx.nyxchat.domain.websocket.model.MediatorFeature
import com.nyx.nyxchat.domain.whistle.MailboxReach
import com.nyx.nyxchat.domain.whistle.MailboxUnavailableException
import com.nyx.nyxchat.domain.whistle.ReceiveDidFactory
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random

/**
 * [ReceiveDidFactory] over the mailbox registry and links. With the maximum anonymity mode on, a DID
 * comes back only once its link is authenticated, its tag key is registered with the wake log (on
 * that link, and in the pre-PIN wake store), and its `in` mark is paid for when the wallet holds a
 * token. Every frame goes on the mailbox's own link, never on the main socket.
 */
@Singleton
class ReceiveDidFactoryImpl @Inject internal constructor(
    private val mode: MaxAnonymityMode,
    private val navia: NaviaManager,
    private val registry: MailboxRegistry,
    private val links: MailboxLinks,
    private val wakeStore: WakeTagStore,
    private val wakeScheduler: WakeLogScheduler,
    private val pay: PayFunding,
    private val settle: dagger.Lazy<MainSocketSettler>,
    @IoDispatcher private val io: CoroutineDispatcher,
) : ReceiveDidFactory {

    internal var clock: () -> Long = System::currentTimeMillis
    internal var random: Random = Random.Default

    override fun usesMailboxes(): Boolean = mode.isOn()

    // A new mailbox is brought up whatever asked for it, such as a request of a linked device
    override suspend fun create(serviceEndpoint: String, routingKeys: List<String>, conversation: String?, replaces: String?): String = withContext(MailboxReach.Unbound) {
        if (!usesMailboxes()) return@withContext normalDid(serviceEndpoint, routingKeys)
        val did = registry.mint(serviceEndpoint, routingKeys, conversation, replaces)
        try {
            if (!links.dial(did)) throw MailboxUnavailableException()
            registerWake(did)
            pay.fund(emptyList(), MarkKind.IN, did, group = false)
            registry.setState(did, MailboxState.ACTIVE)
        } catch (e: Exception) {
            // Cancellation included: a DID nobody got must not stay on the mediator or in the registry
            withContext(NonCancellable) { forget(did) }
            throw if (e is CancellationException || e is MailboxUnavailableException) e else MailboxUnavailableException()
        }
        did
    }

    /** Before the caller advertises it, the main socket is up: with mailboxes about, nothing else would have kept it so. */
    private suspend fun normalDid(serviceEndpoint: String, routingKeys: List<String>): String {
        val did = navia.generateDid(serviceEndpoint, routingKeys)
        if (registry.hasAny()) {
            settle.get().bringUp()
        }
        return did
    }

    private suspend fun registerWake(did: String) {
        val key = registry.wakeKeyOf(did) ?: throw MailboxUnavailableException()
        val members = JSONObject().put("platform", PLATFORM).put("push_key", key).put("wakes", JSONArray().put("message"))
        val reply = links.request(did, TYPE_PUSH_REGISTER, setOf(MediatorFeature.WAKELOG), members, REQUEST_TIMEOUT_MS)
        if (reply.result != ControlResult.Acked) {
            Logger.w(TAG, "A mailbox's wake registration was not acknowledged")
            throw MailboxUnavailableException()
        }
        withContext(io) {
            wakeStore.register(key)
            wakeScheduler.sync()
        }
    }

    override suspend fun bind(did: String, conversation: String) {
        if (!registry.isMailbox(did)) return
        registry.bindConversation(did, conversation)
    }

    override suspend fun discard(did: String): Boolean {
        if (!registry.isMailbox(did)) return true
        // A row that is gone was closed before: nothing is left but its marks
        if (!registry.has(did)) {
            pay.forgetMailbox(did)
            return true
        }
        // The row stays CLOSING until the close is acknowledged. Its close frame waits for a due time drawn hours ahead, so a run
        // of deletes does not put a run of rare `mailbox-close` frames on the mediator; nothing is urgent, the wake key goes now.
        registry.markClosing(did, clock() + random.nextLong(CLOSE_DELAY_MIN_MS, CLOSE_DELAY_MAX_MS + 1))
        val key = registry.wakeKeyOf(did)
        withContext(io) {
            if (key != null) wakeStore.unregister(key)
            wakeScheduler.sync()
        }
        return false
    }

    override suspend fun close(did: String): Boolean {
        if (!registry.has(did)) return true
        registry.setState(did, MailboxState.CLOSING)
        if (!closedOnMediator(did)) {
            Logger.w(TAG, "A mailbox was not closed on the mediator; it stays for another try")
            return false
        }
        forget(did)
        settleMainSocket()
        return true
    }

    private suspend fun closedOnMediator(did: String): Boolean = repeat(CLOSE_ATTEMPTS) {
        if (links.dial(did) && links.request(did, TYPE_MAILBOX_CLOSE, emptySet(), JSONObject(), REQUEST_TIMEOUT_MS).result == ControlResult.Acked) return true
    }.let { false }

    private suspend fun forget(did: String) {
        val key = registry.wakeKeyOf(did)
        links.retire(did)
        // A DID that is never used again keeps no keys: nothing can be packed from it or unpacked for it. A failure leaves the keys and goes on
        try {
            navia.removeDidKeysIfOpen(did)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(TAG, "The keys of a closed mailbox were not removed (${e.javaClass.simpleName})")
        }
        registry.remove(did)
        pay.forgetMailbox(did)
        withContext(io) {
            if (key != null) wakeStore.unregister(key)
            wakeScheduler.sync()
        }
    }

    private suspend fun settleMainSocket() = try {
        settle.get()()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(TAG, "The main socket was not settled (${e.javaClass.simpleName})")
    }

    private companion object {
        const val TAG = "ReceiveDidFactory"
        const val PLATFORM = "wakelog"
        const val TYPE_PUSH_REGISTER = "https://didcomm.org/navia/1.0/push-register"
        const val TYPE_MAILBOX_CLOSE = "https://didcomm.org/navia/1.0/mailbox-close"
        const val REQUEST_TIMEOUT_MS = 20_000L
        const val CLOSE_ATTEMPTS = 2
        const val HOUR_MS = 60L * 60 * 1000
        const val CLOSE_DELAY_MIN_MS = HOUR_MS
        const val CLOSE_DELAY_MAX_MS = 12 * HOUR_MS
    }
}
