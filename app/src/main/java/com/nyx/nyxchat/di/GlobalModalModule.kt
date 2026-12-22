package com.nyx.nyxchat.di

import com.nyx.nyxchat.di.DefaultDispatcher
import com.nyx.nyxchat.domain.auth.AuthenticationStateManager
import com.nyx.nyxchat.domain.group.usecase.AcceptGroupInviteUseCase
import com.nyx.nyxchat.domain.group.usecase.CreateGroupUseCase
import com.nyx.nyxchat.domain.group.usecase.GetPendingGroupInvitesUseCase
import com.nyx.nyxchat.domain.group.usecase.RejectGroupInviteUseCase
import com.nyx.nyxchat.domain.invite.handler.InvitationPrompter
import com.nyx.nyxchat.domain.invite.usecase.AcceptInvitationUseCase
import com.nyx.nyxchat.domain.invite.usecase.DismissPendingInvitationUseCase
import com.nyx.nyxchat.domain.invite.usecase.GenerateInviteQrCodeWithRetryUseCase
import com.nyx.nyxchat.domain.invite.usecase.ObservePendingInvitationsUseCase
import com.nyx.nyxchat.domain.push.usecase.ApproveDistributorUseCase
import com.nyx.nyxchat.domain.push.usecase.DeclineDistributorUseCase
import com.nyx.nyxchat.domain.push.usecase.ObserveDistributorConsentUseCase
import com.nyx.nyxchat.ui.modal.GlobalModalManager
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object GlobalModalModule {

    /**
     * The use cases go through as [dagger.Lazy]: the manager is built before the PIN, and each of
     * them reaches the encrypted database. The consent ones go through it too: they are read only
     * once a session is open.
     */
    @Provides
    @Singleton
    fun provideGlobalModalManager(
        acceptInvitationUseCase: dagger.Lazy<AcceptInvitationUseCase>,
        generateInviteQrCodeWithRetryUseCase: dagger.Lazy<GenerateInviteQrCodeWithRetryUseCase>,
        createGroupUseCase: dagger.Lazy<CreateGroupUseCase>,
        acceptGroupInviteUseCase: dagger.Lazy<AcceptGroupInviteUseCase>,
        rejectGroupInviteUseCase: dagger.Lazy<RejectGroupInviteUseCase>,
        getPendingGroupInvitesUseCase: dagger.Lazy<GetPendingGroupInvitesUseCase>,
        observeDistributorConsentUseCase: dagger.Lazy<ObserveDistributorConsentUseCase>,
        approveDistributorUseCase: dagger.Lazy<ApproveDistributorUseCase>,
        declineDistributorUseCase: dagger.Lazy<DeclineDistributorUseCase>,
        observePendingInvitationsUseCase: dagger.Lazy<ObservePendingInvitationsUseCase>,
        dismissPendingInvitationUseCase: dagger.Lazy<DismissPendingInvitationUseCase>,
        authenticationStateManager: AuthenticationStateManager,
        @AppNavigation navigationHandler: NavigationHandler,
        @DefaultDispatcher bitmapDispatcher: CoroutineDispatcher,
    ): GlobalModalManager = GlobalModalManager(
        acceptInvitationUseCase = acceptInvitationUseCase,
        generateInviteQrCodeWithRetryUseCase = generateInviteQrCodeWithRetryUseCase,
        createGroupUseCase = createGroupUseCase,
        acceptGroupInviteUseCase = acceptGroupInviteUseCase,
        rejectGroupInviteUseCase = rejectGroupInviteUseCase,
        getPendingGroupInvitesUseCase = getPendingGroupInvitesUseCase,
        observeDistributorConsentUseCase = observeDistributorConsentUseCase,
        approveDistributorUseCase = approveDistributorUseCase,
        declineDistributorUseCase = declineDistributorUseCase,
        observePendingInvitationsUseCase = observePendingInvitationsUseCase,
        dismissPendingInvitationUseCase = dismissPendingInvitationUseCase,
        authenticationStateManager = authenticationStateManager,
        navigationHandler = navigationHandler,
        bitmapDispatcher = bitmapDispatcher,
    )

    /**
     * The domain-side port of [GlobalModalManager]. Unscoped on purpose: it hands out the singleton
     * above rather than holding state of its own.
     */
    @Provides
    fun provideInvitationPrompter(globalModalManager: GlobalModalManager): InvitationPrompter = globalModalManager
}
