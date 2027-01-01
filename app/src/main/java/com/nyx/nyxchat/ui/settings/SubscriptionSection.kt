package com.nyx.nyxchat.ui.settings

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.core.net.toUri
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.auth.unlessLocked
import com.nyx.nyxchat.domain.pay.BillingPeriod
import com.nyx.nyxchat.domain.pay.DateLabel
import com.nyx.nyxchat.domain.pay.FamilySlots
import com.nyx.nyxchat.domain.pay.ObserveSubscriptionUseCase
import com.nyx.nyxchat.domain.pay.PayDevices
import com.nyx.nyxchat.domain.pay.PaywallReason
import com.nyx.nyxchat.domain.pay.PaywallRequests
import com.nyx.nyxchat.domain.pay.Plan
import com.nyx.nyxchat.domain.pay.PlayProducts
import com.nyx.nyxchat.domain.pay.PlayStore
import com.nyx.nyxchat.domain.pay.RedeemCodeUseCase
import com.nyx.nyxchat.domain.pay.RedeemResult
import com.nyx.nyxchat.domain.pay.SubscriptionStatus
import com.nyx.nyxchat.domain.pay.Tier
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.components.BottomSheetModal
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.GlassTextField
import com.nyx.nyxchat.ui.components.NoPersonalizedLearning
import com.nyx.nyxchat.ui.inapp.LocalInAppNotifier
import com.nyx.nyxchat.ui.inapp.NoticeTone
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.platform.currentLocale
import com.nyx.nyxchat.ui.settings.components.SettingsRow
import com.nyx.nyxchat.ui.settings.components.SettingsSection
import com.nyx.nyxchat.ui.settings.components.SettingsSectionDivider
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import javax.inject.Inject

@HiltViewModel
class SubscriptionViewModel @Inject constructor(
    observe: ObserveSubscriptionUseCase,
    private val requests: PaywallRequests,
    private val slots: FamilySlots,
    store: PlayStore,
) : ViewModel() {
    /** False in a build with no store: nothing is bought here, only a code redeemed. */
    val sells: Boolean = store.sells

    val status: StateFlow<SubscriptionStatus> = observe().stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_MS), SubscriptionStatus.Hidden)

    fun openPaywall() = requests.open(PaywallReason.SETTINGS)

    suspend fun familyCodes(): Int = unlessLocked(0) { slots.list().size }

    private companion object {
        const val STOP_MS = 5_000L
    }
}

/** The result of a typed code, as the person reads it. */
@HiltViewModel
class RedeemViewModel @Inject constructor(private val redeem: RedeemCodeUseCase, private val devices: PayDevices) : ViewModel() {
    /** A linked device has no purchase of its own to add a code to. */
    suspend fun canRedeem(): Boolean = unlessLocked(false) { devices.isMain() }

    suspend fun redeem(code: String): RedeemResult = redeem.invoke(code)
}

/**
 * Settings, Subscription: the plan and what is known of how it is paid and until when, then what the person may do about it.
 * Nothing shows while the mediator is not asking for a subscription.
 */
@Composable
internal fun SubscriptionSection(navigationHandler: NavigationHandler?, modifier: Modifier = Modifier, viewModel: SubscriptionViewModel = hiltViewModel()) {
    val status by viewModel.status.collectAsStateWithLifecycle()
    if (!status.showsSettings) return
    val context = LocalContext.current
    val locale = currentLocale()
    var redeeming by remember { mutableStateOf(false) }
    val redeemer = hiltViewModel<RedeemViewModel>()
    val canRedeem by produceState(false, redeemer) { value = redeemer.canRedeem() }
    val offersSubscribe = (viewModel.sells || status.canStartTrial) && !status.isLinked && (status.canSubscribe || status.tier != Tier.ACTIVE) && !status.isLifetime
    val familyCodes by produceState(0, viewModel, status.plan) { value = viewModel.familyCodes() }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall)) {
        if (status.showsBanner) {
            Text(text = stringResource(if (status.plan == Plan.TRIAL) R.string.subscription_trial_ended_banner else R.string.subscription_ended_banner), color = MaterialTheme.colorScheme.onBackground, style = MaterialTheme.typography.bodyMedium)
        }
        status.monthUsedUpUntil?.let {
            Text(text = stringResource(R.string.subscription_month_used_up, formatDay(it, locale)), color = MaterialTheme.colorScheme.onBackground, style = MaterialTheme.typography.bodyMedium)
        }
        if (status.lifetimeBeside) {
            Text(text = stringResource(R.string.subscription_lifetime_still_renews), color = MaterialTheme.colorScheme.onBackground, style = MaterialTheme.typography.bodyMedium)
        }
        SettingsSection(title = stringResource(R.string.subscription_section)) {
            FactRow(
                label = stringResource(R.string.subscription_plan),
                value = stringResource(planName(status)),
                supportingText = if (status.trialStarting) stringResource(R.string.paywall_trial_starting) else null,
            )
            status.billing?.let {
                SettingsSectionDivider()
                FactRow(stringResource(R.string.subscription_billing), stringResource(billingName(it)))
            }
            status.dateLabel?.takeIf { status.date != null || it == DateLabel.RENEWS_ON }?.let { label ->
                SettingsSectionDivider()
                FactRow(
                    label = stringResource(dateLabelName(label)),
                    value = status.date?.let { formatDay(it, locale) } ?: stringResource(R.string.subscription_renews),
                    supportingText = status.daysLeft?.let { pluralStringResource(R.plurals.subscription_days_left, it, it) },
                )
            }
            if (status.plan == Plan.CODE && !status.isLinked && status.tier != Tier.ENDED) {
                SettingsSectionDivider()
                FactRow(stringResource(R.string.subscription_paid_with), stringResource(R.string.subscription_paid_by_code))
            }
            if (status.plan == Plan.FAMILY_MEMBER) {
                SettingsSectionDivider()
                FactRow(stringResource(R.string.subscription_paid_by), stringResource(R.string.subscription_family_organiser))
            }
            if (status.isLinked) {
                SettingsSectionDivider()
                FactRow(stringResource(R.string.subscription_managed_on), stringResource(R.string.subscription_main_device))
            }
            if (status.showsTokensLeft) {
                SettingsSectionDivider()
                FactRow(stringResource(R.string.subscription_tokens_left), status.tokensLeft.toString())
            }
            if (status.plan == Plan.FAMILY && navigationHandler != null) {
                SettingsSectionDivider()
                SettingsRow(
                    label = stringResource(R.string.family_title),
                    value = stringResource(R.string.subscription_family_codes_count, familyCodes, FamilySlots.MAX_SLOTS),
                    onClick = { navigationHandler.navigate(Destinations.FAMILY_SLOTS) { launchSingleTop = true } },
                    onClickLabel = stringResource(R.string.family_title),
                )
            }
            if (offersSubscribe) {
                SettingsSectionDivider()
                SettingsRow(
                    label = stringResource(offerName(status)),
                    onClick = viewModel::openPaywall,
                    onClickLabel = stringResource(R.string.subscription_see_plans),
                )
            }
            if (status.canChangePlan && navigationHandler != null) {
                SettingsSectionDivider()
                SettingsRow(
                    label = stringResource(R.string.subscription_change_plan),
                    onClick = { navigationHandler.navigate(Destinations.paywallRoute(PaywallReason.CHANGE)) { launchSingleTop = true } },
                    onClickLabel = stringResource(R.string.subscription_change_plan),
                )
            }
            if (viewModel.sells && status.managedInPlay && !status.endedWithinMonth) {
                SettingsSectionDivider()
                SettingsRow(
                    label = stringResource(R.string.subscription_manage),
                    onClick = { context.startActivity(Intent(Intent.ACTION_VIEW, manageUrl(status.plan).toUri())) },
                    onClickLabel = stringResource(R.string.subscription_manage),
                )
            }
            // With Subscribe on show the paywall offers the code; without it this row is the only way in
            if (BuildConfig.PAY_CODE_ENTRY && canRedeem && !offersSubscribe && !status.isLifetime) {
                SettingsSectionDivider()
                SettingsRow(
                    label = stringResource(R.string.redeem_title),
                    supportingText = if (viewModel.sells) null else stringResource(R.string.redeem_sold_at),
                    onClick = { redeeming = true },
                    onClickLabel = stringResource(R.string.redeem_title),
                )
            }
        }
    }
    if (redeeming) RedeemCodeSheet(viewModel = redeemer, onDismiss = { redeeming = false })
}

/** The sheet where an activation code or a family code is typed. */
@Composable
internal fun RedeemCodeSheet(viewModel: RedeemViewModel, onDismiss: () -> Unit) {
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    // Said under the field: a notice would be drawn behind the sheet's own window
    var refused by remember { mutableStateOf(false) }
    val notifier = LocalInAppNotifier.current
    val scope = rememberCoroutineScope()
    BottomSheetModal(title = stringResource(R.string.redeem_title), onDismiss = onDismiss) {
        // A code is a case-sensitive secret: no autocorrect may change it, and the keyboard must not learn it
        NoPersonalizedLearning {
            GlassTextField(
                value = code,
                onValueChange = {
                    code = it
                    refused = false
                },
                label = stringResource(R.string.redeem_field),
                singleLine = true,
                enabled = !busy,
                isError = refused,
                supportingText = if (refused) stringResource(R.string.redeem_refused) else null,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Ascii,
                ),
            )
        }
        GlassButton(
            text = stringResource(R.string.redeem_confirm),
            onClick = {
                busy = true
                scope.launch {
                    val result = viewModel.redeem(code)
                    busy = false
                    when (result) {
                        RedeemResult.EMPTY -> Unit
                        RedeemResult.ACCEPTED -> {
                            notifier.show(R.string.redeem_accepted, NoticeTone.Info)
                            onDismiss()
                        }
                        RedeemResult.REFUSED -> refused = true
                        RedeemResult.ALREADY_ISSUED -> {
                            notifier.show(R.string.redeem_already_issued, NoticeTone.Info)
                            onDismiss()
                        }
                        RedeemResult.NOT_YET -> {
                            notifier.show(R.string.redeem_not_yet, NoticeTone.Info)
                            onDismiss()
                        }
                        RedeemResult.UNKNOWN -> {
                            notifier.show(R.string.redeem_unknown, NoticeTone.Info)
                            onDismiss()
                        }
                    }
                }
            },
            modifier = Modifier.padding(top = Dimensions.spacingMedium),
            size = ButtonSize.Medium,
            fillMaxWidth = true,
            enabled = code.isNotBlank() && !busy,
            icon = null,
        )
    }
}

/** A row that only says something: it goes nowhere. */
@Composable
private fun FactRow(label: String, value: String, supportingText: String? = null) {
    SettingsRow(label = label, supportingText = supportingText, value = value, onClick = {}, onClickLabel = label, enabled = false, showChevron = false)
}

/** The free month is named only while it runs: before its tokens are in, and once it ended, the plan is Free, and so is a plan that ended. */
internal fun planName(status: SubscriptionStatus): Int = when {
    status.trialStarting -> R.string.subscription_plan_trial
    status.planIsFree -> R.string.subscription_plan_free
    status.plan == Plan.TRIAL -> R.string.subscription_plan_trial
    status.plan == Plan.FAMILY || status.plan == Plan.FAMILY_MEMBER -> R.string.subscription_plan_family
    else -> R.string.subscription_plan_solo
}

internal fun billingName(period: BillingPeriod): Int = if (period == BillingPeriod.MONTHLY) R.string.subscription_billing_monthly else R.string.subscription_billing_yearly

internal fun dateLabelName(label: DateLabel): Int = when (label) {
    DateLabel.RENEWS_ON -> R.string.subscription_renews_on
    DateLabel.ENDS_ON -> R.string.subscription_ends_on
    DateLabel.VALID_UNTIL -> R.string.subscription_valid_until
    DateLabel.ENDED_ON -> R.string.subscription_ended_on
}

/** What the row that opens the paywall says, as the paywall's own button does. */
internal fun offerName(status: SubscriptionStatus): Int = when {
    status.canStartTrial -> R.string.paywall_start_trial
    status.boughtBefore -> R.string.subscription_renew
    else -> R.string.paywall_subscribe
}

/** The calendar day as it was told, in the locale's medium style: no zone moves it. */
internal fun formatDay(day: LocalDate, locale: Locale): String = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(day)

private fun manageUrl(plan: Plan?): String {
    val sku = if (plan == Plan.FAMILY) PlayProducts.FAMILY else PlayProducts.SOLO
    return "https://play.google.com/store/account/subscriptions?sku=$sku&package=com.nyx.nyxchat"
}
