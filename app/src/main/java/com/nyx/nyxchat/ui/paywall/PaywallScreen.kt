package com.nyx.nyxchat.ui.paywall

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.BuildConfig
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.pay.PaywallReason
import com.nyx.nyxchat.domain.pay.PlanChoice
import com.nyx.nyxchat.ui.Destinations
import com.nyx.nyxchat.ui.backup.BackupActionScaffold
import com.nyx.nyxchat.ui.components.FlatButton
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.components.InfoModal
import com.nyx.nyxchat.ui.components.PaywallCodeLink
import com.nyx.nyxchat.ui.components.PaywallLegalLinks
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.platform.currentLocale
import com.nyx.nyxchat.ui.settings.RedeemCodeSheet
import com.nyx.nyxchat.ui.settings.RedeemViewModel
import com.nyx.nyxchat.ui.settings.components.ChoiceRow
import com.nyx.nyxchat.ui.settings.components.SettingsCard
import com.nyx.nyxchat.ui.settings.components.SettingsRow
import com.nyx.nyxchat.ui.settings.components.SettingsSection
import com.nyx.nyxchat.ui.settings.formatDay
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.Dimensions

private const val STORE_NAME = "Google Play"

@Composable
fun PaywallScreen(
    navigationHandler: NavigationHandler,
    modifier: Modifier = Modifier,
    viewModel: PaywallViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    var redeeming by remember { mutableStateOf(false) }
    val redeemer = hiltViewModel<RedeemViewModel>()
    val canRedeem by produceState(false, redeemer) { value = redeemer.canRedeem() }
    val setup = state.reason == PaywallReason.SETUP
    val change = state.reason == PaywallReason.CHANGE
    val leave = { if (setup) navigationHandler.navigateAndClearStack(Destinations.HOME) else navigationHandler.navigateUp() }
    LaunchedEffect(viewModel) { viewModel.done.collect { leave() } }
    // The last setup step has no way back but Continue free, like the steps before it
    BackHandler(enabled = setup) {}
    val showsBuy = !state.linked && state.offered.isNotEmpty()
    val showsTrial = !state.linked && !state.loading && state.canStartTrial
    val canContinueFree = setup || state.reason == PaywallReason.ARRIVAL
    val redeemable = BuildConfig.PAY_CODE_ENTRY && canRedeem
    val haveOne = !change && (state.sells || redeemable)
    BackupActionScaffold(
        title = stringResource(R.string.paywall_title),
        modifier = modifier,
        onBack = if (setup) null else navigationHandler::navigateUp,
        showButton = showsBuy || showsTrial || canContinueFree,
        button = { placed ->
            Column(modifier = placed, verticalArrangement = Arrangement.spacedBy(Dimensions.buttonGap)) {
                if (showsTrial) {
                    GlassButton(
                        text = stringResource(R.string.paywall_start_trial),
                        onClick = {
                            viewModel.startFreeMonth()
                            leave()
                        },
                        size = ButtonSize.Large,
                        fillMaxWidth = true,
                        icon = null,
                    )
                }
                if (showsBuy) {
                    GlassButton(
                        text = stringResource(
                            when {
                                change -> R.string.subscription_change_plan
                                state.selected?.freeTrial == true -> R.string.paywall_start_trial
                                state.boughtBefore -> R.string.subscription_renew
                                else -> R.string.paywall_subscribe
                            },
                        ),
                        onClick = { activity?.let(viewModel::buy) },
                        size = ButtonSize.Large,
                        fillMaxWidth = true,
                        enabled = !state.busy && !state.pending && activity != null,
                        icon = null,
                    )
                }
                if (canContinueFree) {
                    FlatButton(
                        text = stringResource(if (state.pending) R.string.pin_entry_continue else R.string.paywall_continue_free),
                        onClick = {
                            viewModel.continueFree()
                            leave()
                        },
                        size = ButtonSize.Medium,
                        fillMaxWidth = true,
                    )
                }
            }
        },
        content = {
            // A build that sells nothing knows what it offers only once the status is read: until then it says so and draws no more
            if (state.loading && !state.sells) {
                Text(text = stringResource(R.string.paywall_preparing), color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f), style = MaterialTheme.typography.bodyMedium)
                return@BackupActionScaffold
            }
            if (state.storeUnavailableCard) StoreUnavailableCard()
            val reasonLine = state.usedUpLine?.let { stringResource(R.string.subscription_month_used_up, formatDay(it, currentLocale())) }
                ?: stringResource(reasonText(if (state.linked) PaywallReason.LINKED else state.reason, codesOnly = !state.sells, trial = showsTrial))
            Text(text = reasonLine, color = MaterialTheme.colorScheme.onBackground, style = MaterialTheme.typography.bodyLarge)
            if (state.showsContactNote) {
                Text(text = stringResource(R.string.paywall_reason_contact_note), color = MaterialTheme.colorScheme.onBackground, style = MaterialTheme.typography.bodyMedium)
            }
            if (showsTrial && !canContinueFree && state.reason != PaywallReason.SETTINGS) {
                Text(text = stringResource(R.string.paywall_trial_free_note), color = MaterialTheme.colorScheme.onBackground, style = MaterialTheme.typography.bodyMedium)
            }
            if (state.trialStarting && !state.loading) {
                Text(text = stringResource(R.string.paywall_trial_starting), color = MaterialTheme.colorScheme.onBackground, style = MaterialTheme.typography.bodyMedium)
            }
            if (!state.linked) {
                state.shownNotice?.takeUnless { state.storeUnavailableCard }?.let { Text(text = stringResource(noticeText(it)), color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.75f), style = MaterialTheme.typography.bodyMedium) }
                // A tap on buy waits for the keys document, over Tor for a while
                if (state.loading || (state.busy && !state.canBuy)) {
                    Text(text = stringResource(R.string.paywall_preparing), color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f), style = MaterialTheme.typography.bodyMedium)
                }
                if (showsCompare(state.reason, state.linked)) PaywallCompare()
                if (state.offered.isNotEmpty()) {
                    SettingsCard {
                        Column(modifier = Modifier.selectableGroup()) {
                            state.offered.forEach { choice ->
                                ChoiceRow(
                                    label = "${stringResource(if (choice.family) R.string.paywall_plan_family else R.string.subscription_plan_solo)}  ${priceText(choice)}",
                                    description = if (choice.freeTrial && !change) stringResource(R.string.paywall_trial_note) else null,
                                    selected = choice == state.selected,
                                    onSelect = { viewModel.select(choice) },
                                )
                            }
                        }
                    }
                }
                if (!state.sells) PaywallCodeLink()
                if (haveOne) HaveOneTable(sells = state.sells, redeemable = redeemable, onRestore = viewModel::restore, onRedeem = { redeeming = true })
                if (state.sells) {
                    Text(text = stringResource(R.string.paywall_renewal_note), color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f), style = MaterialTheme.typography.bodySmall)
                }
                PaywallLegalLinks(modifier = Modifier.fillMaxWidth())
            }
        },
    )
    state.answer?.let { answer ->
        val nothing = answer == PaywallNotice.NOTHING_TO_RESTORE
        InfoModal(
            isVisible = true,
            title = stringResource(if (nothing) R.string.subscription_nothing_to_restore_title else R.string.paywall_title),
            message = stringResource(noticeText(answer), STORE_NAME),
            primaryButtonText = stringResource(R.string.verify_link_ok),
            onPrimaryClick = viewModel::dismissAnswer,
            onDismiss = viewModel::dismissAnswer,
            icon = NyxIcons.InfoCircle,
        )
    }
    // No Back, outside tap or close: the step goes on only by Continue, or by the plans Play sends meanwhile
    InfoModal(
        isVisible = state.storeUnavailableModal,
        title = stringResource(R.string.paywall_store_unavailable_title),
        message = stringResource(R.string.paywall_store_unavailable_message, STORE_NAME),
        primaryButtonText = stringResource(R.string.pin_entry_continue),
        onPrimaryClick = {
            viewModel.continueFree()
            leave()
        },
        onDismiss = {},
        isDismissible = false,
        icon = NyxIcons.InfoCircle,
    )
    if (redeeming) RedeemCodeSheet(viewModel = redeemer, onDismiss = { redeeming = false })
}

/** Play out of reach on the screen opened after setup: said at the top, until the plans Play sends replace it. */
@Composable
private fun StoreUnavailableCard() {
    SettingsCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(Dimensions.paddingMedium)
                .semantics(mergeDescendants = true) {},
            horizontalArrangement = Arrangement.spacedBy(Dimensions.spacingMedium),
            verticalAlignment = Alignment.Top,
        ) {
            NyxIcon(glyph = NyxIcons.InfoCircle, contentDescription = null, tint = MaterialTheme.colorScheme.onBackground)
            Text(text = stringResource(R.string.paywall_store_unavailable_card, STORE_NAME), color = MaterialTheme.colorScheme.onBackground, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** Restore purchases where a store sells, and Redeem an activation code. */
@Composable
private fun HaveOneTable(sells: Boolean, redeemable: Boolean, onRestore: () -> Unit, onRedeem: () -> Unit) {
    SettingsSection(title = stringResource(R.string.paywall_have_one)) {
        if (sells) {
            SettingsRow(label = stringResource(R.string.paywall_restore), onClick = onRestore, onClickLabel = stringResource(R.string.paywall_restore), showChevron = false)
        }
        if (redeemable) {
            SettingsRow(label = stringResource(R.string.redeem_title), onClick = onRedeem, onClickLabel = stringResource(R.string.redeem_title))
        }
    }
}

@Composable
private fun priceText(choice: PlanChoice): String = when (choice.billingPeriod) {
    "P1M" -> stringResource(R.string.paywall_price_month, choice.formattedPrice)
    "P1Y" -> stringResource(R.string.paywall_price_year, choice.formattedPrice)
    else -> choice.formattedPrice
}

/** [codesOnly]: the build sells no plan, so a subscription is a code bought on the site and redeemed here. [trial]: the free month is there to start, which the two reasons that are a pick say first. */
internal fun reasonText(reason: PaywallReason, codesOnly: Boolean, trial: Boolean = false): Int = when (reason) {
    PaywallReason.ARRIVAL, PaywallReason.SETUP -> when {
        trial -> R.string.paywall_reason_arrival_trial
        codesOnly -> R.string.paywall_reason_arrival_code
        else -> R.string.paywall_reason_arrival
    }
    PaywallReason.SETTINGS -> when {
        trial -> R.string.paywall_reason_settings_trial
        codesOnly -> R.string.paywall_reason_settings_code
        else -> R.string.paywall_reason_settings
    }
    PaywallReason.GROUP -> R.string.paywall_reason_group
    PaywallReason.CALL -> R.string.paywall_reason_call
    PaywallReason.FIRST_CONTACT -> R.string.paywall_reason_contact
    PaywallReason.LINKED -> R.string.paywall_reason_linked
    PaywallReason.CHANGE -> R.string.paywall_reason_change
}

private fun noticeText(notice: PaywallNotice): Int = when (notice) {
    PaywallNotice.PLAY_UNAVAILABLE -> R.string.paywall_play_unavailable
    PaywallNotice.PENDING -> R.string.paywall_pending
    PaywallNotice.NOTHING_TO_RESTORE -> R.string.subscription_nothing_to_restore
    PaywallNotice.ALREADY_THIS_PLAN -> R.string.paywall_already_this_plan
    PaywallNotice.FAILED -> R.string.subscription_failed
}
