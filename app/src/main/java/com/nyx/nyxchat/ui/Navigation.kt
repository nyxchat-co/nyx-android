package com.nyx.nyxchat.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.pay.PaywallReason
import com.nyx.nyxchat.ui.aboutyou.AboutYouScreen
import com.nyx.nyxchat.ui.account.DeleteAccountScreen
import com.nyx.nyxchat.ui.appearance.AppearanceSetupScreen
import com.nyx.nyxchat.ui.backup.CreateBackupScreen
import com.nyx.nyxchat.ui.backup.RestoreFileScreen
import com.nyx.nyxchat.ui.biometrics.BiometricsScreen
import com.nyx.nyxchat.ui.call.AutoLaunchSheet
import com.nyx.nyxchat.ui.call.LockScreenCallsSheet
import com.nyx.nyxchat.ui.calls.CallInfoScreen
import com.nyx.nyxchat.ui.calls.CallInfoViewModel
import com.nyx.nyxchat.ui.contactinfo.VerifyLinkHost
import com.nyx.nyxchat.ui.duress.DuressPinDroppedSheet
import com.nyx.nyxchat.ui.inapp.LocalInAppNotifier
import com.nyx.nyxchat.ui.inapp.NoticeText
import com.nyx.nyxchat.ui.inapp.NoticeTone
import com.nyx.nyxchat.ui.inapp.NyxNotice
import com.nyx.nyxchat.ui.inapp.TransientNotices
import com.nyx.nyxchat.ui.invite.InviteLinkHost
import com.nyx.nyxchat.ui.login.LogInScreen
import com.nyx.nyxchat.ui.login.ResumeWorkViewModel
import com.nyx.nyxchat.ui.main.MainScreen
import com.nyx.nyxchat.ui.modal.GlobalModalManager
import com.nyx.nyxchat.ui.modal.GlobalModals
import com.nyx.nyxchat.ui.modal.anyModalVisible
import com.nyx.nyxchat.ui.modal.rememberGlobalModalManager
import com.nyx.nyxchat.ui.navigation.LocalAppLocked
import com.nyx.nyxchat.ui.navigation.ObserveNavigationEvents
import com.nyx.nyxchat.ui.navigation.pastPin
import com.nyx.nyxchat.ui.newcontact.NewContactScreen
import com.nyx.nyxchat.ui.paywall.PaywallScreen
import com.nyx.nyxchat.ui.paywall.PaywallViewModel
import com.nyx.nyxchat.ui.paywall.PlansBackBannerHost
import com.nyx.nyxchat.ui.paywall.SubscriptionEndedBannerHost
import com.nyx.nyxchat.ui.pinsetup.PinSetupScreen
import com.nyx.nyxchat.ui.presence.PresenceCheckScreen
import com.nyx.nyxchat.ui.privacylevel.PrivacyLevelSetupScreen
import com.nyx.nyxchat.ui.settings.LinkedDevicesScreen
import com.nyx.nyxchat.ui.settings.RelinkSheet
import com.nyx.nyxchat.ui.settings.family.FamilySlotsScreen
import com.nyx.nyxchat.ui.share.ShareTargetScreen
import com.nyx.nyxchat.ui.share.rememberPendingShareStore
import com.nyx.nyxchat.ui.storage.LowSpaceBanner
import com.nyx.nyxchat.ui.storage.StorageChatScreen
import com.nyx.nyxchat.ui.storage.StorageChatViewModel
import com.nyx.nyxchat.ui.storage.StorageScreen
import com.nyx.nyxchat.ui.toroffer.StandardOfferHost
import com.nyx.nyxchat.ui.transfer.LinkJoinScreen
import com.nyx.nyxchat.ui.transfer.RestoreTransferScreen
import com.nyx.nyxchat.ui.transfer.SendTransferScreen
import com.nyx.nyxchat.ui.update.ClockFaultBannerHost
import com.nyx.nyxchat.ui.update.FlexibleUpdateBannerHost
import com.nyx.nyxchat.ui.update.UpdateLinkViewModel
import com.nyx.nyxchat.ui.update.UpdateReadOnlyBannerHost
import com.nyx.nyxchat.ui.update.UpdateRequiredHost
import com.nyx.nyxchat.ui.update.rememberOpenUpdate
import com.nyx.nyxchat.ui.welcome.ClearAppDataScreen
import com.nyx.nyxchat.ui.welcome.WelcomeScreen
import com.nyx.nyxchat.ui.whistles.directory.OrgDetailScreen
import com.nyx.nyxchat.ui.whistles.directory.OrgDetailViewModel
import com.nyx.nyxchat.ui.whistles.directory.OrgDirectoryScreen
import com.nyx.nyxchat.ui.whistles.start.StartWhistleScreen
import com.nyx.nyxchat.ui.whistles.start.StartWhistleViewModel
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource

/**
 * Destinations the user can only reach after finishing setup and unlocking the app.
 *
 * Global modals driven by background events (an incoming group invite, say) render only here —
 * onboarding must not be interrupted by a conversation the user has not agreed to yet.
 */
private val POST_ONBOARDING_ROUTES = setOf(
    Destinations.HOME,
    Destinations.PAYWALL_ROUTE,
    Destinations.FAMILY_SLOTS,
    Destinations.CHAT_ROUTE_WITH_MESSAGE,
    Destinations.NEW_CONTACT,
    Destinations.GROUP_MEMBERS_ROUTE,
    Destinations.CHANGE_PIN,
    Destinations.DURESS_PIN,
    Destinations.PRESENCE_CHECK,
    Destinations.DELETE_ACCOUNT,
    Destinations.HIDDEN_CODE,
    Destinations.HIDDEN_CHATS,
    Destinations.ARCHIVED_CHATS_ROUTE,
    Destinations.TOR_SETTINGS,
    Destinations.TOR_ADVANCED,
    Destinations.LICENCES,
    Destinations.ORG_DIRECTORY,
    Destinations.ORG_DETAIL_ROUTE,
    Destinations.START_WHISTLE_ROUTE,
    Destinations.ATTACHMENT_VIEWER_ROUTE,
    Destinations.CONVERSATION_MEDIA_ROUTE,
    Destinations.SHARE_TARGET,
    Destinations.BACKUP_CREATE,
    Destinations.TRANSFER_SEND,
    Destinations.LINKED_DEVICES,
    Destinations.STORAGE,
    Destinations.STORAGE_CHAT_ROUTE,
    Destinations.CALL_INFO_ROUTE,
)

@Composable
fun MainNavigation(
    navigationViewModel: NavigationViewModel = hiltViewModel(),
    globalModalManager: GlobalModalManager = rememberGlobalModalManager(),
) {
    val navController = rememberNavController()
    val startDestination by navigationViewModel.startDestination.collectAsStateWithLifecycle()
    val navigationHandler = navigationViewModel.navigationHandler

    // Global Modal Manager - Available on ALL screens (like React Provider)
    val groupInviteModalState by globalModalManager.groupInviteModalState.collectAsState()
    val modalHazeState = remember { HazeState() }

    // Group modals belong to the signed-in part of the app. An invite that arrived earlier must
    // not interrupt welcome/PIN/biometrics/terms, so the destination gates rendering on top of
    // the authentication check the modal manager already applies.
    // A locked app is on no route past the PIN, whatever a restored back stack holds until the login screen replaces it.
    val isLocked = LocalAppLocked.current
    val currentRoute = navController.currentBackStackEntryAsState().value?.destination?.route.takeUnless { isLocked }
    val isPastOnboarding = currentRoute in POST_ONBOARDING_ROUTES
    val showGroupInviteModal = groupInviteModalState.isVisible && isPastOnboarding

    val isAnyGlobalModalVisible = isPastOnboarding && globalModalManager.anyModalVisible(showGroupInviteModal)

    // A share from another app waits for a conversation (docs/protocols/attachments.md, "On the device"). The picker opens
    // on top of wherever the user is, so Back returns there, and only past the PIN: the lock leaves
    // the login screen alone on the stack, which is no post-onboarding route, and the picker
    // follows the PIN. Nothing is popped: a draft or a half-written report stays.
    val pendingShare = rememberPendingShareStore()
    val shareAwaitingTarget by pendingShare.awaitingTarget.collectAsStateWithLifecycle(initialValue = null)
    LaunchedEffect(shareAwaitingTarget, currentRoute) {
        if (shareAwaitingTarget != null && currentRoute in POST_ONBOARDING_ROUTES && currentRoute != Destinations.SHARE_TARGET) {
            navController.navigate(Destinations.SHARE_TARGET) { launchSingleTop = true }
        }
    }

    // The paywall asked for by a gate, or by the call window (which has no navigation of its own). Past the PIN only: a
    // request made while locked waits on the login screen and opens once the app is open.
    val paywallRequest by navigationViewModel.paywallRequests.pending.collectAsStateWithLifecycle()
    LaunchedEffect(paywallRequest, currentRoute) {
        val reason = paywallRequest ?: return@LaunchedEffect
        if (currentRoute !in POST_ONBOARDING_ROUTES) return@LaunchedEffect
        if (currentRoute != Destinations.PAYWALL_ROUTE) navController.navigate(Destinations.paywallRoute(reason)) { launchSingleTop = true }
        navigationViewModel.paywallRequests.taken(reason)
    }

    // Observe navigation events in a lifecycle-aware manner
    navController.ObserveNavigationEvents(navigationHandler, navigationViewModel::isBehindPin)

    // One-shot confirmations from the global modal manager (invitation accepted, connection now
    // active). Acknowledgements and not conditions, so they go to the notifier rather than the
    // banner at the top of AppContent.
    TransientNotices(globalModalManager.transientMessages)
    val notifier = LocalInAppNotifier.current
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(globalModalManager, lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            globalModalManager.deleteAsked.collect { name ->
                notifier.show(NyxNotice(NoticeTone.Success, NoticeText(R.string.delete_both_sides_asked_to_erase, listOf(name)), isPastPinOnly = true))
            }
        }
    }

    // Wait for start destination to be determined
    startDestination?.let { destination ->
        Column(modifier = Modifier.fillMaxSize()) {
            // Past the PIN only: both read the connection, which does not exist before it
            if (isPastOnboarding) ClockFaultBannerHost()
            // The way back to the store after the update sheet was dismissed to read-only
            if (isPastOnboarding) UpdateReadOnlyBannerHost()
            // A newer build Play lists while the mediator still takes this one
            if (isPastOnboarding) FlexibleUpdateBannerHost()
            // A subscription that ended: the person can still receive, and sees how to start again. The plans need no banner that leads to them
            if (isPastOnboarding && currentRoute != Destinations.PAYWALL_ROUTE) SubscriptionEndedBannerHost()
            // The store had no plans when the person met it, and has them now
            if (isPastOnboarding && currentRoute != Destinations.PAYWALL_ROUTE) PlansBackBannerHost()
            // Shows only while the phone is almost full and the user has not dismissed it
            if (isPastOnboarding) {
                LowSpaceBanner(onOpenStorage = { navController.navigate(Destinations.STORAGE) { launchSingleTop = true } })
            }
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                NavHost(
                    navController = navController,
                    startDestination = destination,
                    modifier = if (isAnyGlobalModalVisible) {
                        Modifier.hazeSource(modalHazeState)
                    } else {
                        Modifier
                    },
                ) {
                    composable(Destinations.WELCOME) {
                        WelcomeScreen(
                            navigationHandler = navigationHandler,
                        )
                    }

                    composable(Destinations.CLEAR_APP_DATA) {
                        ClearAppDataScreen()
                    }

                    composable(Destinations.PIN_CODE_SET_UP) {
                        PinSetupScreen(
                            navigationHandler = navigationHandler,
                        )
                    }

                    composable(Destinations.PRIVACY_LEVEL_SETUP) {
                        PrivacyLevelSetupScreen(navigationHandler = navigationHandler)
                    }

                    composable(Destinations.APPEARANCE_SETUP) {
                        AppearanceSetupScreen(navigationHandler = navigationHandler)
                    }

                    pastPin(Destinations.BACKUP_CREATE) {
                        CreateBackupScreen(navigationHandler = navigationHandler)
                    }

                    pastPin(Destinations.STORAGE) {
                        StorageScreen(navigationHandler = navigationHandler)
                    }

                    pastPin(
                        route = Destinations.STORAGE_CHAT_ROUTE,
                        arguments = listOf(navArgument(StorageChatViewModel.ARG_CONVERSATION_ID) { type = NavType.StringType }),
                    ) {
                        StorageChatScreen(navigationHandler = navigationHandler)
                    }

                    pastPin(
                        route = Destinations.CALL_INFO_ROUTE,
                        arguments = listOf(navArgument(CallInfoViewModel.ARG_CONVERSATION_ID) { type = NavType.StringType }),
                    ) {
                        CallInfoScreen(navigationHandler = navigationHandler)
                    }

                    pastPin(Destinations.TRANSFER_SEND) {
                        SendTransferScreen(navigationHandler = navigationHandler)
                    }

                    composable(Destinations.RESTORE_FILE) {
                        RestoreFileScreen(navigationHandler = navigationHandler)
                    }

                    composable(Destinations.LINK_JOIN) {
                        LinkJoinScreen(navigationHandler = navigationHandler)
                    }

                    pastPin(Destinations.LINKED_DEVICES) {
                        LinkedDevicesScreen(navigationHandler = navigationHandler)
                    }

                    composable(Destinations.RESTORE_TRANSFER) {
                        RestoreTransferScreen(navigationHandler = navigationHandler)
                    }

                    composable(Destinations.BIOMETRICS) {
                        BiometricsScreen(
                            navigationHandler = navigationHandler,
                        )
                    }

                    composable(Destinations.ABOUT_YOU) {
                        AboutYouScreen(
                            navigationHandler = navigationHandler,
                        )
                    }

                    composable(Destinations.LOGIN) {
                        val resumeWork: ResumeWorkViewModel = hiltViewModel()
                        LogInScreen(
                            navigationHandler = navigationHandler,
                            onUpdate = rememberOpenUpdate(hiltViewModel<UpdateLinkViewModel>().channel),
                            routeToResume = resumeWork::routeToResume,
                        )
                    }

                    pastPin(Destinations.HOME) {
                        val arrival: HomeArrivalViewModel = hiltViewModel()
                        LaunchedEffect(arrival) { arrival.onShown() }
                        MainScreen(
                            navigationHandler = navigationHandler,
                        )
                        LockScreenCallsSheet()
                        AutoLaunchSheet()
                        RelinkSheet()
                        DuressPinDroppedSheet()
                    }

                    chatDestination(navigationHandler)

                    pastPin(Destinations.NEW_CONTACT) {
                        NewContactScreen(
                            navigationHandler = navigationHandler,
                        )
                    }

                    settingsDestinations(navController, navigationHandler)

                    // Not among the post-onboarding routes: no banner, invite or share picker over the last setup step
                    pastPin(
                        route = Destinations.SETUP_SUBSCRIPTION,
                        arguments = listOf(
                            navArgument(PaywallViewModel.ARG_REASON) {
                                type = NavType.StringType
                                defaultValue = PaywallReason.SETUP.name
                            },
                        ),
                    ) {
                        PaywallScreen(navigationHandler = navigationHandler)
                    }

                    pastPin(
                        route = Destinations.PAYWALL_ROUTE,
                        arguments = listOf(navArgument(PaywallViewModel.ARG_REASON) { type = NavType.StringType }),
                    ) {
                        PaywallScreen(navigationHandler = navigationHandler)
                    }

                    pastPin(Destinations.FAMILY_SLOTS) {
                        FamilySlotsScreen(navigationHandler = navigationHandler)
                    }

                    pastPin(Destinations.PRESENCE_CHECK) {
                        PresenceCheckScreen(
                            navigationHandler = navigationHandler,
                        )
                    }

                    pastPin(Destinations.DELETE_ACCOUNT) {
                        DeleteAccountScreen(
                            navigationHandler = navigationHandler,
                        )
                    }

                    hiddenChatsDestination(navigationHandler)

                    archivedChatsDestination()

                    groupMembersDestination()

                    pastPin(Destinations.ORG_DIRECTORY) {
                        OrgDirectoryScreen()
                    }

                    pastPin(
                        route = Destinations.ORG_DETAIL_ROUTE,
                        arguments = listOf(
                            navArgument(OrgDetailViewModel.ARG_ORG_ID) { type = NavType.StringType },
                        ),
                    ) {
                        // The organisation id arrives through SavedStateHandle.
                        OrgDetailScreen()
                    }

                    pastPin(
                        route = Destinations.START_WHISTLE_ROUTE,
                        arguments = listOf(
                            navArgument(StartWhistleViewModel.ARG_ORG_ID) { type = NavType.StringType },
                        ),
                    ) {
                        StartWhistleScreen()
                    }

                    pastPin(Destinations.SHARE_TARGET) {
                        ShareTargetScreen()
                    }

                    conversationMediaDestination()

                    attachmentViewerDestination()
                }

                // Past the PIN only, as they name people; the manager keeps an open one through the lock
                if (isPastOnboarding) GlobalModals(globalModalManager, modalHazeState, showGroupInviteModal)

                // A verification link opened from outside asks before it verifies, past the PIN only
                if (isPastOnboarding) VerifyLinkHost(hazeState = modalHazeState)
                // Past the PIN, so a link opened while locked waits for it and then shows at once
                if (isPastOnboarding) InviteLinkHost()

                // Update screens: Play's immediate update, or the blocking sheet where Play offers none
                if (isPastOnboarding) UpdateRequiredHost()
                // Past the PIN, so the sheet goes with the lock
                if (isPastOnboarding) StandardOfferHost()
            }
        }
    }
}
