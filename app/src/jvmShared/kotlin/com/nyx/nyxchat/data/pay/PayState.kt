package com.nyx.nyxchat.data.pay

import com.nyx.nyxchat.data.directory.DirectoryTrustAnchors
import com.nyx.nyxchat.data.local.database.dao.MailboxDao
import com.nyx.nyxchat.data.local.preferences.AutoDownloadPreferences
import com.nyx.nyxchat.domain.pay.PayDirectoryKeys
import com.nyx.nyxchat.domain.pay.PayStateStore
import org.json.JSONObject
import java.time.LocalDate
import java.time.format.DateTimeParseException
import javax.inject.Inject
import javax.inject.Singleton

/** [PayStateStore] in the encrypted preferences, where the bridge choice lives. */
@Singleton
class PayStatePrefs @Inject constructor(
    private val preferences: AutoDownloadPreferences,
    private val mailboxes: dagger.Lazy<MailboxDao>,
) : PayStateStore {
    override val document: String? get() = preferences.getString(KEY_DOCUMENT)

    override val highestVersion: Long get() = preferences.getString(KEY_VERSION)?.toLongOrNull() ?: 0L

    override var lapsed: Boolean
        get() = preferences.getString(KEY_LAPSED) == "1"
        set(value) = preferences.putString(KEY_LAPSED, if (value) "1" else "0")

    override fun accept(json: String, version: Long) {
        preferences.putString(KEY_DOCUMENT, json)
        if (version > highestVersion) preferences.putString(KEY_VERSION, version.toString())
    }

    override fun notBefore(key: String): Long? = preferences.getString("$KEY_NOT_BEFORE$key")?.toLongOrNull()

    override fun setNotBefore(key: String, at: Long) = preferences.putString("$KEY_NOT_BEFORE$key", at.toString())

    override fun pendingOwner(epoch: String): String? = preferences.getString("$KEY_PENDING_OWNER$epoch")

    override fun setPendingOwner(epoch: String, owner: String) = preferences.putString("$KEY_PENDING_OWNER$epoch", owner)

    override fun clearPendingOwner(epoch: String) = preferences.putString("$KEY_PENDING_OWNER$epoch", "")

    override fun given(deviceId: String, epoch: String): Int = preferences.getString("$KEY_GIVEN$deviceId/$epoch")?.toIntOrNull() ?: 0

    override fun setGiven(deviceId: String, epoch: String, count: Int) = preferences.putString("$KEY_GIVEN$deviceId/$epoch", count.toString())

    override suspend fun mailboxNotBefore(mailbox: String, epoch: String): Long? = mailboxes.get().get(mailbox)?.takeIf { it.renewEpoch == epoch }?.renewNotBefore

    override suspend fun setMailboxNotBefore(mailbox: String, epoch: String, at: Long) = mailboxes.get().setRenewal(mailbox, epoch, at)

    override fun paidThrough(kind: String): LocalDate? = try {
        preferences.getString("$KEY_PAID_THROUGH$kind")?.takeIf { it.isNotEmpty() }?.let(LocalDate::parse)
    } catch (e: DateTimeParseException) {
        null
    }

    override fun setPaidThrough(kind: String, date: LocalDate) = preferences.putString("$KEY_PAID_THROUGH$kind", date.toString())

    override var lifetimeOwner: String?
        get() = preferences.getString(KEY_LIFETIME_OWNER)?.takeIf { it.isNotEmpty() }
        set(value) = preferences.putString(KEY_LIFETIME_OWNER, value.orEmpty())

    override fun usedUp(epoch: String): Boolean = preferences.getString("$KEY_USED_UP$epoch") == "1"

    override fun setUsedUp(epoch: String, usedUp: Boolean) {
        if (usedUp != usedUp(epoch)) preferences.putString("$KEY_USED_UP$epoch", if (usedUp) "1" else "")
    }

    private companion object {
        const val KEY_USED_UP = "pay_used_up_"
        const val KEY_LIFETIME_OWNER = "pay_lifetime_owner"
        const val KEY_PAID_THROUGH = "pay_paid_through_"
        const val KEY_GIVEN = "pay_given_"
        const val KEY_PENDING_OWNER = "pay_pending_owner_"
        const val KEY_NOT_BEFORE = "pay_not_before_"
        const val KEY_DOCUMENT = "pay_keys_document"
        const val KEY_VERSION = "pay_keys_version"
        const val KEY_LAPSED = "pay_lapsed"
    }
}

/** The directory keys compiled into this build, picked by the `sig.key_id` of the document. */
@Singleton
class AnchoredDirectoryKeys @Inject constructor() : PayDirectoryKeys {
    override fun keyFor(json: String): ByteArray? = try {
        DirectoryTrustAnchors.publicKeyFor(JSONObject(json).getJSONObject("sig").getString("key_id"))
    } catch (e: org.json.JSONException) {
        null
    }
}
