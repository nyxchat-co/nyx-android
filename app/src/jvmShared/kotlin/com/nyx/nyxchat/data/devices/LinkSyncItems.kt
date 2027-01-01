package com.nyx.nyxchat.data.devices

import com.nyx.nyxchat.data.local.database.entity.OwnDeviceEntity
import com.nyx.nyxchat.data.sync.ContactSource
import com.nyx.nyxchat.data.sync.OtherSyncItems
import com.nyx.nyxchat.domain.devices.DeviceLeaver
import com.nyx.nyxchat.domain.devices.JoinAccountUseCase
import com.nyx.nyxchat.domain.devices.LinkDeviceUseCase
import com.nyx.nyxchat.domain.devices.LinkFrameHandler
import com.nyx.nyxchat.domain.devices.LinkFrames
import com.nyx.nyxchat.domain.devices.LinkItems
import com.nyx.nyxchat.domain.devices.MainReplacedGuard
import com.nyx.nyxchat.domain.devices.RootRequests
import com.nyx.nyxchat.domain.devices.UnlinkDeviceUseCase
import com.nyx.nyxchat.domain.pay.PayEngine
import com.nyx.nyxchat.domain.pay.TokenItems
import com.nyx.nyxchat.domain.sync.SyncItem
import com.nyx.nyxchat.utils.logging.Logger
import org.json.JSONObject
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Where the `sync` items of linking, calls and payments land (protocol 7.7), once [com.nyx.nyxchat.data.sync.SyncApplier] has
 * checked that their sender may send them. Each goes to the code that owns it: the snapshot and the lists to the join,
 * the device keys to the main device's book of lists, `ask` and `answer` to the root requests, `tokens` to the payment engine, `ring` to the call
 * ring tokens, `closings-want` to a linked device's closings, `closings` to the main device's store of them, and `unlink` and `account-delete` to the device leaving its account. An
 * item that is not the shape of its kind is dropped.
 */
@Singleton
class LinkSyncItems @Inject constructor(
    private val join: dagger.Lazy<JoinAccountUseCase>,
    private val lists: dagger.Lazy<OwnDeviceLists>,
    private val requests: dagger.Lazy<RootRequests>,
    private val pay: dagger.Lazy<PayEngine>,
    private val link: dagger.Lazy<LinkDeviceUseCase>,
    private val ring: dagger.Lazy<RingTokens>,
    private val leaver: dagger.Lazy<DeviceLeaver>,
    private val unlink: dagger.Lazy<UnlinkDeviceUseCase>,
    private val contacts: dagger.Lazy<ContactSource>,
    private val closings: dagger.Lazy<LinkedClosings>,
    private val held: dagger.Lazy<DeviceClosings>,
) : OtherSyncItems {

    override suspend fun take(from: OwnDeviceEntity, item: SyncItem.Other) {
        when (item.t) {
            LinkItems.SNAPSHOT -> LinkItems.parseSnapshot(item)?.let { join.get().onSnapshot(it) }
            LinkItems.LISTS -> LinkItems.parseLists(item)?.let { join.get().onLists(it) }
            LinkItems.DEVICE_KEYS -> LinkItems.parseDeviceKeys(item)?.let {
                lists.get().takeKeys(from, it)
                link.get().deviceReady(from.id)
                // The new device is given its share of the month's tokens as soon as it is on the list
                pay.get().giveToDevices()
            }
            LinkItems.CLOSINGS_WANT -> closings.get().answer(from)
            LinkItems.CLOSINGS -> LinkItems.parseClosings(item)?.let { held.get().take(from, it) }
            LinkItems.ASK -> LinkItems.parseAsk(item)?.let { requests.get().take(from.toDomain(), it) }
            LinkItems.ANSWER -> LinkItems.parseAnswer(item)?.let { requests.get().onAnswer(it, from.main) }
            LinkItems.TOKENS -> TokenItems.parse(item.json)?.let { pay.get().take(it) }
            LinkItems.RING -> LinkItems.parseRing(item)?.let { ring.get().take(it) }
            LinkItems.UNLINK -> if (!join.get().resetBeforeDone()) leaver.get().leave(notice = null)
            LinkItems.ACCOUNT_DELETE -> leaver.get().leave(notice = null)
            LinkItems.LEFT -> {
                link.get().left(from.id)
                unlink.get().left(from.id)
            }
            LinkItems.CONTACT -> LinkItems.parseContact(item)?.let { rows ->
                // An app of 1.0 can send one ahead of the snapshot, which would then not be filed
                if (!join.get().awaitsSnapshot() && contacts.get().file(rows, fromMain = from.main).isNotEmpty()) join.get().mintNew()
            }
            else -> Logger.d(TAG, "A sync item with no owner yet dropped")
        }
    }

    private companion object {
        const val TAG = "DEVICE_LINK"
    }
}

/** Hands the first frames of a link pair to the use case that owns each. */
@Singleton
class LinkFrameTaker @Inject constructor(
    private val join: dagger.Lazy<JoinAccountUseCase>,
    private val link: dagger.Lazy<LinkDeviceUseCase>,
    private val mainReplaced: MainReplacedGuard,
) : LinkFrameHandler {

    override suspend fun take(type: String, from: String, to: String, body: JSONObject?) {
        if (mainReplaced.isReplaced.value) return
        when (type) {
            LinkFrames.TYPE_LINK -> LinkFrames.parseLink(body)?.let { join.get().onLink(to, from, it) }
            LinkFrames.TYPE_ACCEPT -> LinkFrames.parseAccept(body)?.let { link.get().accepted(from, it) }
            LinkFrames.TYPE_REFUSED -> LinkFrames.parseRefused(body)?.let { join.get().onRefused(to, it) }
        }
    }
}
