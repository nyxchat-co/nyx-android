package com.nyx.nyxchat.ui.gcall

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.auth.unlessLocked
import com.nyx.nyxchat.domain.call.CallRoute
import com.nyx.nyxchat.domain.gcall.GroupCallController
import com.nyx.nyxchat.domain.gcall.GroupCallFailure
import com.nyx.nyxchat.domain.gcall.GroupCallJoin
import com.nyx.nyxchat.domain.gcall.GroupCallState
import com.nyx.nyxchat.domain.model.AvatarRef
import com.nyx.nyxchat.domain.pay.PaywallReason
import com.nyx.nyxchat.domain.pay.PaywallRequests
import com.nyx.nyxchat.domain.user.ProfilePictureRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

/** The group call screen's door to the call layer: events in, state and the group's name out. */
@HiltViewModel
class GroupCallViewModel @Inject constructor(
    private val controller: dagger.Lazy<GroupCallController>,
    private val paywall: PaywallRequests,
    private val auth: AuthenticationStateManager,
    private val pictures: ProfilePictureRepository,
) : ViewModel() {
    val state: StateFlow<GroupCallState> get() = controller.get().state
    val video get() = controller.get().video

    /** While the app is locked the screen names neither the group nor anyone in it; the call goes on. */
    val isLocked: StateFlow<Boolean> get() = auth.isLocked

    private val mutableTitle = MutableStateFlow<String?>(null)
    val title: StateFlow<String?> = mutableTitle.asStateFlow()

    /** Our own picture, for our tile. Read only while the call is drawn in full, so not while the app is locked. */
    fun ownPicture(): Flow<AvatarRef?> = pictures.observeOwn()

    private var titleFor: String? = null

    fun askPaywall() = paywall.open(PaywallReason.CALL)

    /** Looks the name of [groupId] up once; null drops it. */
    fun loadTitle(groupId: String?) {
        if (groupId == titleFor) return
        titleFor = groupId
        if (groupId == null) {
            mutableTitle.value = null
            return
        }
        viewModelScope.launch { mutableTitle.value = unlessLocked(null) { controller.get().groupName(groupId) } }
    }

    suspend fun worksHere(): Boolean = unlessLocked(true) { controller.get().worksHere() }

    /** Whether joining [callId] shows the phone's IP address to the call server, so the person is asked first; null when the call is gone. */
    suspend fun needsWarning(callId: String): Boolean? = unlessLocked(false) { controller.get().callOf(callId)?.let { controller.get().needsWarning(it.groupId) } }

    /** Joins the call [join] names, [warned] once the person confirmed the IP sheet for it; [onRefused] hears why it was not taken. */
    fun join(join: GroupCallJoin, warned: Boolean, onRefused: (GroupCallFailure) -> Unit) {
        viewModelScope.launch { unlessLocked(GroupCallFailure.UNAVAILABLE) { controller.get().join(join, warned) }?.let(onRefused) }
    }

    fun setMuted(muted: Boolean) = controller.get().setMuted(muted)

    fun setCamera(on: Boolean) = controller.get().setCamera(on)

    fun flipCamera() = controller.get().flipCamera()

    fun setScreenShare(sourceId: String?) = controller.get().setScreenShare(sourceId)

    fun setRoute(route: CallRoute) = controller.get().setRoute(route)

    fun hangUp() = controller.get().hangUp()

    fun dismiss() = controller.get().dismiss()

    fun onScreenVisible(visible: Boolean) = controller.get().onScreenVisible(visible)

    fun showVideoOf(visible: Set<String>, focused: String?) = controller.get().showVideoOf(visible, focused)
}
