package com.nyx.nyxchat.ui.paywall

import androidx.compose.foundation.clickable
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.pay.ObserveSubscriptionUseCase
import com.nyx.nyxchat.domain.pay.PaywallReason
import com.nyx.nyxchat.domain.pay.PaywallRequests
import com.nyx.nyxchat.domain.pay.Plan
import com.nyx.nyxchat.domain.pay.PlansBack
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.whistles.components.WhistleBanner
import com.nyx.nyxchat.ui.whistles.components.WhistleBannerAction
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import javax.inject.Inject

/** Which "ended" banner shows, if any: while the mediator enforces and the subscription is ENDED, until the person closes it for this session. */
enum class EndedBanner { SUBSCRIPTION, TRIAL }

/** The banner of an ended subscription or free month. */
@HiltViewModel
class SubscriptionBannerViewModel @Inject constructor(
    observe: ObserveSubscriptionUseCase,
    private val requests: PaywallRequests,
) : ViewModel() {
    private val dismissed = MutableStateFlow(false)

    val banner: Flow<EndedBanner?> = combine(observe(), dismissed) { status, closed ->
        when {
            !status.showsBanner || closed -> null
            status.plan == Plan.TRIAL -> EndedBanner.TRIAL
            else -> EndedBanner.SUBSCRIPTION
        }
    }

    val visible: Flow<Boolean> = banner.map { it != null }

    fun dismiss() {
        dismissed.value = true
    }

    fun openPaywall() = requests.open(PaywallReason.SETTINGS)
}

/**
 * The quiet banner at the top of the signed-in app once a subscription, or the free month, has ended: "Subscription
 * ended. You still receive, and can reply to subscribers", with See plans and a close. It draws nothing while the mediator does not
 * enforce. Compose it only past the PIN, with the other app-wide banners.
 */
@Composable
fun SubscriptionEndedBannerHost(
    modifier: Modifier = Modifier,
    viewModel: SubscriptionBannerViewModel = hiltViewModel(),
) {
    val banner by viewModel.banner.collectAsStateWithLifecycle(initialValue = null)
    val shown = banner ?: return
    WhistleBanner(
        message = stringResource(if (shown == EndedBanner.TRIAL) R.string.subscription_trial_ended_banner else R.string.subscription_ended_banner),
        modifier = modifier,
        action = {
            WhistleBannerAction(label = stringResource(R.string.subscription_see_plans), onClick = viewModel::openPaywall)
            IconButton(onClick = viewModel::dismiss) {
                NyxIcon(
                    glyph = NyxIcons.X,
                    contentDescription = stringResource(R.string.update_flexible_dismiss),
                    tint = MaterialTheme.colorScheme.onBackground,
                )
            }
        },
    )
}

/** The banner that the plans are there now, after the store had none when the person met it. A tap opens them; either way it goes for good. */
@HiltViewModel
class PlansBackBannerViewModel @Inject constructor(
    private val plansBack: PlansBack,
    private val requests: PaywallRequests,
) : ViewModel() {
    val shown: StateFlow<Boolean> = plansBack.shown

    fun open() {
        plansBack.close()
        requests.open(PaywallReason.SETTINGS)
    }

    fun close() = plansBack.close()
}

/** "Subscriptions are available now", in the strip of the connection banner, with a close. Compose it only past the PIN, with the other app-wide banners. */
@Composable
fun PlansBackBannerHost(
    modifier: Modifier = Modifier,
    viewModel: PlansBackBannerViewModel = hiltViewModel(),
) {
    val shown by viewModel.shown.collectAsStateWithLifecycle()
    if (!shown) return
    val label = stringResource(R.string.plans_back_banner)
    WhistleBanner(
        message = label,
        modifier = modifier.clickable(onClickLabel = label, role = Role.Button, onClick = viewModel::open),
        action = {
            IconButton(onClick = viewModel::close) {
                NyxIcon(
                    glyph = NyxIcons.X,
                    contentDescription = stringResource(R.string.update_flexible_dismiss),
                    tint = MaterialTheme.colorScheme.onBackground,
                )
            }
        },
    )
}
