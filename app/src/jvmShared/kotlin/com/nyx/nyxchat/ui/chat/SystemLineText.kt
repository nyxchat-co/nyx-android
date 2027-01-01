package com.nyx.nyxchat.ui.chat

import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.control.SystemLine
import com.nyx.nyxchat.ui.platform.DurationUnit
import com.nyx.nyxchat.ui.platform.DurationWidth
import com.nyx.nyxchat.ui.platform.formatMeasure
import com.nyx.nyxchat.ui.platform.isolateBidi
import com.nyx.nyxchat.utils.PlatformContext
import java.util.Locale

/**
 * The words of a [SystemLine], in the device's language. The stored line is a code, so a chat read
 * on a phone set to another language reads in that one.
 */
internal object SystemLineText {

    /**
     * The sentence for [line].
     *
     * @param byName the name of the member who made the change, or null when it is unknown or the
     *   change was learned from a message
     * @param byOwn whether the change came from us, which the sentence says as "you"
     * @param memberName the name of the member a membership line is about
     */
    fun of(
        context: PlatformContext,
        locale: Locale,
        line: SystemLine,
        byName: String?,
        byOwn: Boolean,
        memberName: String? = null,
    ): String = when (line) {
        is SystemLine.TimerChanged -> timerChanged(context, locale, line.secs, byName, byOwn)
        is SystemLine.MemberChanged -> memberChanged(context, line.event, memberName.orEmpty(), byName.orEmpty(), byOwn)
        is SystemLine.Pinned -> when {
            byOwn -> context.getString(R.string.pin_line_you)
            byName != null -> context.getString(R.string.pin_line_other, byName)
            else -> context.getString(R.string.pin_line_unknown)
        }
        is SystemLine.Unpinned -> when {
            byOwn -> context.getString(R.string.unpin_line_you)
            byName != null -> context.getString(R.string.unpin_line_other, byName)
            else -> context.getString(R.string.unpin_line_unknown)
        }
        is SystemLine.NameChanged -> context.getString(R.string.profile_name_changed_line, isolated(line.was), isolated(line.now))
        is SystemLine.DeviceRestored -> context.getString(R.string.contact_device_restored_line)
        is SystemLine.GroupRenamed ->
            if (byOwn) {
                context.getString(R.string.group_renamed_you, isolated(line.now))
            } else {
                context.getString(R.string.group_renamed_other, isolated(byName ?: context.getString(R.string.chat_unknown_user)), isolated(line.now))
            }
        is SystemLine.GroupPictureChanged ->
            if (byOwn) {
                context.getString(R.string.group_picture_changed_you)
            } else {
                context.getString(R.string.group_picture_changed_other, isolated(byName ?: context.getString(R.string.chat_unknown_user)))
            }
    }

    /** [name], a name another person chose, closed off so its direction does not leak into the words around it. */
    private fun isolated(name: String): String = isolateBidi(name)

    private fun memberChanged(context: PlatformContext, event: SystemLine.MemberEvent, memberName: String, byName: String, byOwn: Boolean): String = when (event) {
        SystemLine.MemberEvent.JOINED -> context.getString(R.string.group_member_joined, memberName)
        SystemLine.MemberEvent.LEFT -> context.getString(R.string.group_member_left, memberName)
        SystemLine.MemberEvent.ADMIN ->
            if (byOwn) {
                context.getString(R.string.group_member_admin_you)
            } else {
                context.getString(R.string.group_member_admin, memberName)
            }
        SystemLine.MemberEvent.REMOVED ->
            if (byOwn) {
                context.getString(R.string.group_member_removed_you, memberName)
            } else {
                context.getString(R.string.group_member_removed_other, byName, memberName)
            }
    }

    private fun timerChanged(context: PlatformContext, locale: Locale, secs: Int, byName: String?, byOwn: Boolean): String {
        if (secs == 0) {
            return when {
                byOwn -> context.getString(R.string.chat_timer_off_you)
                byName != null -> context.getString(R.string.chat_timer_off_other, byName)
                else -> context.getString(R.string.chat_timer_off_unknown)
            }
        }
        val duration = duration(locale, secs)
        return when {
            byOwn -> context.getString(R.string.chat_timer_set_you, duration)
            byName != null -> context.getString(R.string.chat_timer_set_other, byName, duration)
            else -> context.getString(R.string.chat_timer_set_unknown, duration)
        }
    }

    /**
     * [secs] as the largest whole unit that holds it exactly, such as "1 day" or "90 seconds",
     * formatted for [locale], spelled out or abbreviated by [width].
     */
    fun duration(locale: Locale, secs: Int, width: DurationWidth = DurationWidth.WIDE): String {
        val (amount, unit) = when {
            secs % WEEK == 0 -> secs / WEEK to DurationUnit.WEEK
            secs % DAY == 0 -> secs / DAY to DurationUnit.DAY
            secs % HOUR == 0 -> secs / HOUR to DurationUnit.HOUR
            secs % MINUTE == 0 -> secs / MINUTE to DurationUnit.MINUTE
            else -> secs to DurationUnit.SECOND
        }
        return formatMeasure(locale, amount, unit, width)
    }

    private const val MINUTE = 60
    private const val HOUR = 3_600
    private const val DAY = 86_400
    private const val WEEK = 604_800
}
