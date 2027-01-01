package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.local.database.dao.ASKED_SCOPE
import com.nyx.nyxchat.data.local.database.dao.ChatSetupRow
import com.nyx.nyxchat.data.local.database.dao.DeviceDao
import com.nyx.nyxchat.data.local.database.dao.EXPLAINED_SCOPE
import com.nyx.nyxchat.data.local.database.dao.MAIN_HOLDS_SCOPE
import com.nyx.nyxchat.data.local.database.dao.OFFERED_SCOPE
import com.nyx.nyxchat.data.local.database.endOnLock
import com.nyx.nyxchat.data.local.database.entity.SyncRevEntity
import com.nyx.nyxchat.di.WebSocketScope
import com.nyx.nyxchat.domain.auth.isLockRefusal
import com.nyx.nyxchat.domain.devices.ChatSetup
import com.nyx.nyxchat.domain.devices.ChatSetups
import com.nyx.nyxchat.domain.devices.DeviceMinter
import com.nyx.nyxchat.domain.devices.MainPair
import com.nyx.nyxchat.domain.storage.StorageClock
import com.nyx.nyxchat.domain.tor.model.PrivacyLevel
import com.nyx.nyxchat.domain.tor.repository.MediatorRouteRepository
import com.nyx.nyxchat.domain.whistle.MailboxDids
import com.nyx.nyxchat.utils.logging.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import javax.inject.Inject
import javax.inject.Singleton

/**
 * [ChatSetups] of a linked device. At Maximum a chat works there once the list the main device signed for its root names our DID, and,
 * for a mailbox made here, once it may write ([NewMailboxWait]): as long as nothing is sealed from it, the line stays. Below Maximum
 * only a chat whose DID is a mailbox no list names yet keeps the line: what tells the main device of that DID still has its time to
 * wait. On the main device no chat is read.
 *
 * The person may ask for one chat at Maximum ([ask]). The ask runs in the session's scope, so leaving the screen takes nothing back, and
 * the chat says from then on that it is being set up. Done, it is noted under the DID, so it ends with it, and [ANSWER_WITHIN_MS] later
 * the chat says that the main device has to be opened.
 */
@Singleton
class RoomChatSetups internal constructor(
    private val dao: DeviceDao,
    private val routes: MediatorRouteRepository,
    private val mailboxes: dagger.Lazy<MailboxDids>,
    private val mainPair: dagger.Lazy<MainPair>,
    private val minter: dagger.Lazy<DeviceMinter>,
    private val waits: dagger.Lazy<NewMailboxWait>,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val dispatcher: CoroutineDispatcher,
) : ChatSetups {

    /** The chats being asked for now, by their id. */
    private val asking = MutableStateFlow(emptySet<String>())

    @Inject
    constructor(
        dao: DeviceDao,
        routes: MediatorRouteRepository,
        mailboxes: dagger.Lazy<MailboxDids>,
        mainPair: dagger.Lazy<MainPair>,
        minter: dagger.Lazy<DeviceMinter>,
        waits: dagger.Lazy<NewMailboxWait>,
        @WebSocketScope scope: CoroutineScope,
        clock: StorageClock,
    ) : this(dao, routes, mailboxes, mainPair, minter, waits, scope, clock::nowMillis, Dispatchers.Default)

    override fun observeNotReady(): Flow<Set<String>> = onLinked(emptySet()) { maximum -> notReady(maximum).map { it.keys.toSet() }.catch { report(it) } }.distinctUntilChanged().flowOn(dispatcher)

    override fun observeNoCall(): Flow<Set<String>> = onLinked(emptySet()) { maximum -> notReady(maximum, forCalls = true).map { it.keys.toSet() }.catch { report(it) } }.distinctUntilChanged().flowOn(dispatcher)

    /** A read that fails here leaves the composer closed: open, it would send from a chat that may not work yet. */
    override fun observe(conversationId: String): Flow<ChatSetup?> = onLinked<ChatSetup?>(null) { maximum ->
        val isAsking = asking.map { conversationId in it }.distinctUntilChanged()
        notReady(maximum).map { it[conversationId] }.combine(isAsking, ::Pair).transformLatest { (row, isOnItsWay) ->
            if (row != null && isOnItsWay) emit(ChatSetup.SETTING_UP) else tell(row, maximum)
        }.catch {
            report(it)
            if (!it.isLockRefusal()) emit(ChatSetup.NOT_SET_UP)
        }
    }.distinctUntilChanged().flowOn(dispatcher)

    override suspend fun offersAsk(): Boolean = routes.privacyLevel.first() == PrivacyLevel.MAXIMUM && mainPair.get().isMailbox() && dao.revOf(MAIN_HOLDS_SCOPE) != null

    override suspend fun ask(conversationId: String): Boolean {
        if (!offersAsk()) return false
        // One ask for a chat at a time: a second press is the first one's
        if (conversationId in asking.getAndUpdate { it + conversationId }) return true
        val run = scope.async {
            try {
                minter.get().ask(conversationId) { did ->
                    // What the person asked for waits for no first hours
                    waits.get().asked(did)
                    dao.putRev(SyncRevEntity(ASKED_SCOPE + did, clock()))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "A chat was not asked for (${e.javaClass.simpleName})")
                false
            }
        }
        run.invokeOnCompletion { asking.update { it - conversationId } }
        return run.await()
    }

    override suspend fun isShown(conversationId: String, offer: Boolean): Boolean = dao.revOf(shownScope(offer) + conversationId) != null

    override suspend fun shown(conversationId: String, offer: Boolean) = dao.putRev(SyncRevEntity(shownScope(offer) + conversationId, 1))

    private fun shownScope(offer: Boolean) = if (offer) OFFERED_SCOPE else EXPLAINED_SCOPE

    /** What the chat of [row] says, and for one asked for a moment ago what it says once the wait for an answer is over. */
    private suspend fun FlowCollector<ChatSetup?>.tell(row: ChatSetupRow?, maximum: Boolean) {
        if (row == null) return emit(null)
        val askedAt = row.askedAt?.takeIf { maximum } ?: return emit(stateOf(row, maximum))
        val left = askedAt + ANSWER_WITHIN_MS - clock()
        // A clock set back leaves more than the whole wait
        if (left in 1..ANSWER_WITHIN_MS) {
            emit(ChatSetup.SETTING_UP)
            delay(left)
        }
        emit(ChatSetup.WAITING_FOR_MAIN)
    }

    /** [there] on a linked device, told whether it is at Maximum, and [elsewhere] on the main device. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun <T> onLinked(elsewhere: T, there: (maximum: Boolean) -> Flow<T>): Flow<T> = routes.privacyLevel.map { it == PrivacyLevel.MAXIMUM }.distinctUntilChanged().flatMapLatest { maximum ->
        dao.observeIsLinked().endOnLock().distinctUntilChanged().flatMapLatest { linked -> if (linked) there(maximum) else flowOf(elsewhere) }
    }

    /** The chats that do not work here, by their id; [forCalls] adds those that take messages and no call. */
    private fun notReady(maximum: Boolean, forCalls: Boolean = false): Flow<Map<String, ChatSetupRow>> = dao.observeChatSetups().endOnLock().map { rows ->
        rows.filter { row ->
            if (maximum) {
                row.wait != null || !listed(row) || forCalls && row.did?.let { mailboxes.get().isMailbox(it) } != true
            } else {
                row.did != null && !listed(row) && mailboxes.get().isMailbox(row.did)
            }
        }.associateBy { it.conversationId }
    }

    /**
     * An old chat this device has no DID in is one nothing is being done for, and so is every chat at Maximum where the link pair is no
     * mailbox: nothing is made there.
     */
    private suspend fun stateOf(row: ChatSetupRow, maximum: Boolean): ChatSetup = when {
        row.did == null && !row.isNew -> ChatSetup.NOT_SET_UP
        maximum && !mainPair.get().isMailbox() -> ChatSetup.NOT_SET_UP
        else -> ChatSetup.BEING_SET_UP
    }

    private fun listed(row: ChatSetupRow): Boolean = row.did != null && row.list != null && row.did in DeviceListBlob.devicesOf(row.list)

    private fun report(failure: Throwable) {
        // The type only: a Room error can quote the query and its arguments
        if (!failure.isLockRefusal()) Logger.w(TAG, "The set up chats could not be read (${failure.javaClass.simpleName})")
    }

    internal companion object {
        private const val TAG = "ChatSetups"

        /** How long an open main device takes to answer an ask. */
        const val ANSWER_WITHIN_MS = 2L * 60 * 1000
    }
}
