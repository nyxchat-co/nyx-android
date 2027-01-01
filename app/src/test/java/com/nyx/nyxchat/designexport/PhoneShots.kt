package com.nyx.nyxchat.designexport

import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.Scaffold
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.nyx.nyxchat.domain.attachment.model.AttachmentSendAvailability
import com.nyx.nyxchat.domain.backup.BackupFailure
import com.nyx.nyxchat.domain.backup.BackupSummary
import com.nyx.nyxchat.domain.backup.RecoveryPhrase
import com.nyx.nyxchat.domain.call.CallLogRow
import com.nyx.nyxchat.domain.call.model.CallDirection
import com.nyx.nyxchat.domain.call.model.CallMedia
import com.nyx.nyxchat.domain.call.model.CallOutcome
import com.nyx.nyxchat.domain.devices.LinkRefusal
import com.nyx.nyxchat.domain.gcall.GroupCallControls
import com.nyx.nyxchat.domain.gcall.GroupCallParticipant
import com.nyx.nyxchat.domain.gcall.GroupCallPhase
import com.nyx.nyxchat.domain.gcall.GroupCallState
import com.nyx.nyxchat.domain.gcall.GroupCallVideo
import com.nyx.nyxchat.domain.model.CameraPermissionState
import com.nyx.nyxchat.domain.model.Contact
import com.nyx.nyxchat.domain.model.ContactFilter
import com.nyx.nyxchat.domain.model.ContactGroup
import com.nyx.nyxchat.domain.model.Conversation
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.domain.model.ConversationType
import com.nyx.nyxchat.domain.model.Participant
import com.nyx.nyxchat.domain.model.ParticipantRole
import com.nyx.nyxchat.domain.model.ThemeMode
import com.nyx.nyxchat.domain.pay.PaywallReason
import com.nyx.nyxchat.domain.pay.PlanChoice
import com.nyx.nyxchat.domain.pay.PlayProducts
import com.nyx.nyxchat.domain.security.PresenceInterval
import com.nyx.nyxchat.domain.share.usecase.ShareTargets
import com.nyx.nyxchat.domain.storage.AutoDeletePeriod
import com.nyx.nyxchat.domain.storage.ChatStorageUsage
import com.nyx.nyxchat.domain.storage.StorageTotals
import com.nyx.nyxchat.domain.storage.StorageUsage
import com.nyx.nyxchat.ui.aboutyou.AboutYouContent
import com.nyx.nyxchat.ui.account.DeleteAccountScreen
import com.nyx.nyxchat.ui.account.DeleteAccountUiState
import com.nyx.nyxchat.ui.account.DeleteAccountViewModel
import com.nyx.nyxchat.ui.appearance.AppearanceSetupScreen
import com.nyx.nyxchat.ui.appearance.AppearanceViewModel
import com.nyx.nyxchat.ui.backup.CreateBackupPhase
import com.nyx.nyxchat.ui.backup.CreateBackupScreen
import com.nyx.nyxchat.ui.backup.CreateBackupUiState
import com.nyx.nyxchat.ui.backup.CreateBackupViewModel
import com.nyx.nyxchat.ui.backup.RestoreFilePhase
import com.nyx.nyxchat.ui.backup.RestoreFileScreen
import com.nyx.nyxchat.ui.backup.RestoreFileUiState
import com.nyx.nyxchat.ui.backup.RestoreFileViewModel
import com.nyx.nyxchat.ui.biometrics.BiometricsScreen
import com.nyx.nyxchat.ui.biometrics.BiometricsUiState
import com.nyx.nyxchat.ui.biometrics.BiometricsViewModel
import com.nyx.nyxchat.ui.calls.CallInfoScreen
import com.nyx.nyxchat.ui.calls.CallInfoUiState
import com.nyx.nyxchat.ui.calls.CallInfoViewModel
import com.nyx.nyxchat.ui.calls.CallsScreen
import com.nyx.nyxchat.ui.calls.CallsUiState
import com.nyx.nyxchat.ui.calls.CallsViewModel
import com.nyx.nyxchat.ui.chat.ChatCallEntry
import com.nyx.nyxchat.ui.chat.ChatCallViewModel
import com.nyx.nyxchat.ui.chat.MessageInputSection
import com.nyx.nyxchat.ui.chat.VoiceCapture
import com.nyx.nyxchat.ui.chat.VoiceMeter
import com.nyx.nyxchat.ui.common.OperationState
import com.nyx.nyxchat.ui.components.BottomNavItem
import com.nyx.nyxchat.ui.components.BottomNavigation
import com.nyx.nyxchat.ui.gcall.GroupCallRoot
import com.nyx.nyxchat.ui.gcall.GroupCallViewModel
import com.nyx.nyxchat.ui.navigation.NavigationHandlerImpl
import com.nyx.nyxchat.ui.newcontact.NewContactScreen
import com.nyx.nyxchat.ui.newcontact.NewContactUiState
import com.nyx.nyxchat.ui.newcontact.NewContactViewModel
import com.nyx.nyxchat.ui.paywall.PaywallNotice
import com.nyx.nyxchat.ui.paywall.PaywallScreen
import com.nyx.nyxchat.ui.paywall.PaywallUiState
import com.nyx.nyxchat.ui.paywall.PaywallViewModel
import com.nyx.nyxchat.ui.presence.PresenceCheckScreen
import com.nyx.nyxchat.ui.presence.PresenceCheckViewModel
import com.nyx.nyxchat.ui.presence.PresenceUiState
import com.nyx.nyxchat.ui.qrgenerate.QrGenerateUiState
import com.nyx.nyxchat.ui.qrgenerate.QrGenerateViewModel
import com.nyx.nyxchat.ui.qrscan.CodeEntryProblem
import com.nyx.nyxchat.ui.qrscan.CodeEntrySheet
import com.nyx.nyxchat.ui.qrscan.CodeEntryState
import com.nyx.nyxchat.ui.qrscan.QrScanError
import com.nyx.nyxchat.ui.qrscan.QrScanUiState
import com.nyx.nyxchat.ui.qrscan.QrScanViewModel
import com.nyx.nyxchat.ui.security.PinStepUpPrompt
import com.nyx.nyxchat.ui.selection.ConversationSelection
import com.nyx.nyxchat.ui.selection.ConversationSelectionState
import com.nyx.nyxchat.ui.settings.LinkedDeviceRow
import com.nyx.nyxchat.ui.settings.LinkedDevicesScreen
import com.nyx.nyxchat.ui.settings.LinkedDevicesUiState
import com.nyx.nyxchat.ui.settings.LinkedDevicesViewModel
import com.nyx.nyxchat.ui.settings.family.FamilySlotsScreen
import com.nyx.nyxchat.ui.settings.family.FamilySlotsViewModel
import com.nyx.nyxchat.ui.settings.family.FamilyUiState
import com.nyx.nyxchat.ui.settings.tor.TorSettingsContent
import com.nyx.nyxchat.ui.settings.tor.TorSettingsUiState
import com.nyx.nyxchat.ui.share.ShareTargetContent
import com.nyx.nyxchat.ui.share.ShareTargetUiState
import com.nyx.nyxchat.ui.storage.StorageScreen
import com.nyx.nyxchat.ui.storage.StorageUiState
import com.nyx.nyxchat.ui.storage.StorageViewModel
import com.nyx.nyxchat.ui.transfer.RestoreTransferPhase
import com.nyx.nyxchat.ui.transfer.RestoreTransferScreen
import com.nyx.nyxchat.ui.transfer.RestoreTransferUiState
import com.nyx.nyxchat.ui.transfer.RestoreTransferViewModel
import com.nyx.nyxchat.ui.transfer.SendTransferPhase
import com.nyx.nyxchat.ui.transfer.SendTransferScreen
import com.nyx.nyxchat.ui.transfer.SendTransferUiState
import com.nyx.nyxchat.ui.transfer.SendTransferViewModel
import com.nyx.nyxchat.ui.whistles.WhistleError
import com.nyx.nyxchat.ui.whistles.WhistlesScreen
import com.nyx.nyxchat.ui.whistles.WhistlesUiState
import com.nyx.nyxchat.ui.whistles.WhistlesViewModel
import com.nyx.nyxchat.ui.whistles.directory.DirectoryFilterActions
import com.nyx.nyxchat.ui.whistles.directory.OrgDetailContent
import com.nyx.nyxchat.ui.whistles.directory.OrgDetailUi
import com.nyx.nyxchat.ui.whistles.directory.OrgDetailUiState
import com.nyx.nyxchat.ui.whistles.directory.OrgDirectoryContent
import com.nyx.nyxchat.ui.whistles.directory.OrgDirectoryUiState
import com.nyx.nyxchat.ui.whistles.directory.OrgListItemUi
import com.nyx.nyxchat.ui.whistles.start.StartWhistleContent
import com.nyx.nyxchat.ui.whistles.start.StartWhistleUiState
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever

private const val CONTACT_ALEX = "fake-conversation-alex"

private fun qrBitmap(payload: String): Bitmap {
    val matrix = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, 33, 33, mapOf(com.google.zxing.EncodeHintType.MARGIN to 0))
    val pixels = IntArray(matrix.width * matrix.height) { if (matrix[it % matrix.width, it / matrix.width]) Color.BLACK else Color.WHITE }
    return Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
}

private val contactGroups = listOf(
    ContactGroup("A", listOf(Contact("a1", "Alex", null))),
    ContactGroup("K", listOf(Contact("k1", "Kai", null))),
    ContactGroup("R", listOf(Contact("r1", "Robin", null))),
    ContactGroup("S", listOf(Contact("s1", "Sam", null))),
)

private fun newContact(filter: ContactFilter, selected: Boolean = false): NewContactViewModel = mock<NewContactViewModel>().also {
    val chosen = if (selected) listOf(contactGroups[0].contacts[0].copy(isSelected = true)) else emptyList()
    whenever(it.uiState).thenReturn(
        MutableStateFlow(
            NewContactUiState(
                isLoading = false,
                currentFilter = filter,
                contactGroups = if (selected) listOf(ContactGroup("A", chosen)) + contactGroups.drop(1) else contactGroups,
                selectedContacts = chosen,
                hasSelectedContacts = selected,
            ),
        ),
    )
}

private fun qrGenerate(state: QrGenerateUiState): QrGenerateViewModel = mock<QrGenerateViewModel>().also { whenever(it.uiState).thenReturn(MutableStateFlow(state)) }

private fun qrScan(state: QrScanUiState): QrScanViewModel = mock<QrScanViewModel>().also { whenever(it.uiState).thenReturn(MutableStateFlow(state)) }

private fun shownCode() = QrGenerateUiState(
    generatedDid = "fake-did-not-real",
    qrCodeBitmap = qrBitmap("nyx-demo-" + "q7Zk2mXv9LpR4tWc8aNd"),
    qrData = "nyx-demo-q7Zk2mXv9LpR4tWc8aNd",
    wordCode = listOf("amber", "falcon", "river", "lantern", "orbit", "maple", "quartz", "velvet"),
)

private fun newContactShot(state: String, description: String, filter: ContactFilter, generate: QrGenerateUiState = QrGenerateUiState(), scan: QrScanUiState = QrScanUiState()) = Shot(
    flow = "contacts-invites",
    screen = "new-contact-qr",
    state = state,
    composable = "com.nyx.nyxchat.ui.newcontact.NewContactScreen",
    description = description,
    viewModels = mapOf(
        NewContactViewModel::class.java to newContact(filter),
        QrGenerateViewModel::class.java to qrGenerate(generate),
        QrScanViewModel::class.java to qrScan(scan),
    ),
    content = { NewContactScreen(NavigationHandlerImpl()) },
)

private fun plan(product: String, price: String, period: String, trial: Boolean) = PlanChoice(product, "base", "token", price, period, trial)

private fun paywall(state: PaywallUiState) = mapOf<Class<out androidx.lifecycle.ViewModel>, androidx.lifecycle.ViewModel>(
    PaywallViewModel::class.java to mock<PaywallViewModel>().also {
        whenever(it.state).thenReturn(MutableStateFlow(state))
        whenever(it.done).thenReturn(MutableSharedFlow())
    },
)

private val allPlans = listOf(
    plan(PlayProducts.SOLO, "24,99 EUR", "P1Y", true),
    plan(PlayProducts.SOLO, "2,99 EUR", "P1M", false),
    plan(PlayProducts.FAMILY, "59,99 EUR", "P1Y", true),
    plan(PlayProducts.FAMILY, "6,99 EUR", "P1M", false),
)

private fun paywallShot(state: String, description: String, ui: PaywallUiState) = Shot(
    flow = "settings",
    screen = "subscription-paywall",
    state = state,
    composable = "com.nyx.nyxchat.ui.paywall.PaywallScreen",
    description = description,
    viewModels = paywall(ui),
    content = { PaywallScreen(NavigationHandlerImpl()) },
)

private fun callRow(id: String, name: String?, direction: CallDirection, media: CallMedia, outcome: CallOutcome, minutesAgo: Long, talkSeconds: Long?) = CallLogRow(
    callId = id,
    conversationId = "fake-conversation-$id",
    name = name,
    direction = direction,
    media = media,
    outcome = outcome,
    startedAtMs = System.currentTimeMillis() - minutesAgo * 60_000,
    durationMs = talkSeconds?.times(1_000),
    canCall = true,
)

private fun callsShot(state: String, description: String, rows: List<CallLogRow>, loaded: Boolean = true) = Shot(
    flow = "home",
    screen = "calls-tab",
    state = state,
    composable = "com.nyx.nyxchat.ui.calls.CallsScreen",
    description = description,
    viewModels = mapOf(
        CallsViewModel::class.java to mock<CallsViewModel>().also { whenever(it.uiState).thenReturn(MutableStateFlow(CallsUiState(rows = rows, isLoaded = loaded))) },
        ChatCallViewModel::class.java to mock<ChatCallViewModel>().also {
            whenever(it.listed).thenReturn(MutableStateFlow(true))
            whenever(it.tor).thenReturn(MutableStateFlow(false))
            whenever(it.entry(any(), any(), any(), any())).thenReturn(ChatCallEntry.Ready)
        },
    ),
    content = {
        val bar = 24.dp
        Scaffold(
            containerColor = androidx.compose.ui.graphics.Color.Transparent,
            bottomBar = { BottomNavigation(currentScreen = BottomNavItem.CALLS, onNavigate = {}, badgeCount = 3, systemBarInset = bar) },
        ) { inner ->
            Box(Modifier.fillMaxSize().padding(top = bar)) {
                CallsScreen(NavigationHandlerImpl(), bottomContentPadding = inner.calculateBottomPadding())
            }
        }
    },
)

private fun groupCall(state: GroupCallState): Map<Class<out androidx.lifecycle.ViewModel>, androidx.lifecycle.ViewModel> {
    val video = mock<GroupCallVideo>()
    whenever(video.createView(any(), anyOrNull())).thenAnswer { View(it.getArgument<android.content.Context>(0)).apply { setBackgroundColor(Color.rgb(46, 74, 94)) } }
    whenever(video.createScreenView(any(), any())).thenAnswer { View(it.getArgument<android.content.Context>(0)).apply { setBackgroundColor(Color.rgb(200, 205, 214)) } }
    return mapOf(
        GroupCallViewModel::class.java to mock<GroupCallViewModel>().also {
            whenever(it.state).thenReturn(MutableStateFlow(state))
            whenever(it.title).thenReturn(MutableStateFlow("Weekend plans"))
            whenever(it.isLocked).thenReturn(MutableStateFlow(false))
            whenever(it.video).thenReturn(video)
        },
    )
}

private fun people(sharer: String? = null) = listOf(
    GroupCallParticipant("p1", "fake-did-1", "Alex", null, muted = false, camera = true, speaking = true, proven = true),
    GroupCallParticipant("p2", "fake-did-2", "Sam", null, muted = true, camera = false, speaking = false, proven = true),
    GroupCallParticipant("p3", "fake-did-3", "Robin", null, muted = false, camera = false, speaking = false, proven = true),
)

private fun groupCallShot(state: String, description: String, sharer: String?) = Shot(
    flow = "calls",
    screen = "group-call",
    state = state,
    composable = "com.nyx.nyxchat.ui.gcall.GroupCallRoot",
    darkOnly = true,
    description = description,
    viewModels = groupCall(
        GroupCallState(
            phase = GroupCallPhase.ACTIVE,
            callId = "fake-call",
            groupId = "fake-group",
            participants = people(),
            self = GroupCallControls(muted = false, cameraOn = false),
            connectedAtElapsedMs = SystemClock.elapsedRealtime() - 754_000,
            screenSharer = sharer,
        ),
    ),
    content = { GroupCallRoot(viewModel = androidx.lifecycle.viewmodel.compose.viewModel<GroupCallViewModel>(), join = null, onClose = {}) },
)

private fun composerShot(state: String, number: Int, locked: Boolean) = Shot(
    flow = "chat",
    screen = "composer",
    state = state,
    composable = "com.nyx.nyxchat.ui.chat.ChatComposerBar",
    description = "The composer's row while a voice note is recorded: red dot, time, waveform and the slide to cancel hint stand in the text field; once locked, the bin stands first and Send takes the mic's place.",
    number = number,
    content = {
        Box(Modifier.fillMaxSize()) {
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 12.dp, vertical = 14.dp)) {
                MessageInputSection(
                    fieldState = TextFieldState(),
                    onImagesReceived = null,
                    onSendMessage = {},
                    onEditLast = {},
                    onScheduleClick = null,
                    canSendDraft = false,
                    characterLimit = null,
                    isOverLimit = false,
                    showTooLong = false,
                    onFooterHeightChange = {},
                    attachAvailability = AttachmentSendAvailability.Available,
                    showsVoiceRecorder = true,
                    recorderStarted = true,
                    voiceMeter = MutableStateFlow(VoiceMeter(12_000)),
                    voiceCapture = if (locked) VoiceCapture.LOCKED else VoiceCapture.HELD,
                )
            }
        }
    },
)

private fun org(id: String, name: String, description: String, kind: String, active: Boolean = true) = OrgListItemUi(
    id = id, name = name, description = description, logoUrl = null, verified = true, active = active,
    responseTimeHint = "Usually within 2 days", kind = kind, topics = listOf("Workplace"), languages = listOf("en"), countries = listOf("DE"),
)

private val demoOrgs = listOf(
    org("o1", "Example Newsroom", "An independent newsroom taking tips from sources.", "Media"),
    org("o2", "Sample Workers Union", "Help with problems at work, in confidence.", "Union"),
    org("o3", "Demo Legal Aid", "Free first advice on whistleblowing law.", "Legal aid", active = false),
)

private val noFilters = DirectoryFilterActions({}, {}, {}, {}, {}, {})

private val extraShots = listOf(
    Shot(
        flow = "whistles",
        screen = "org-directory",
        state = "list",
        composable = "com.nyx.nyxchat.ui.whistles.directory.OrgDirectoryContent",
        description = "The directory of organisations that take whistles.",
        content = {
            OrgDirectoryContent(
                state = OrgDirectoryUiState(isLoading = false, organizations = demoOrgs, visibleOrganizations = demoOrgs),
                onBackClick = {},
                onSearchQueryChange = {},
                filterActions = noFilters,
                onRefresh = {},
                onRetryClick = {},
                onOrganizationClick = {},
            )
        },
    ),
    Shot(
        flow = "whistles",
        screen = "org-directory",
        state = "loading",
        composable = "com.nyx.nyxchat.ui.whistles.directory.OrgDirectoryContent",
        description = "The directory while it is being fetched.",
        content = {
            OrgDirectoryContent(
                state = OrgDirectoryUiState(isLoading = true),
                onBackClick = {},
                onSearchQueryChange = {},
                filterActions = noFilters,
                onRefresh = {},
                onRetryClick = {},
                onOrganizationClick = {},
            )
        },
    ),
    Shot(
        flow = "whistles",
        screen = "start-whistle",
        state = "form",
        composable = "com.nyx.nyxchat.ui.whistles.start.StartWhistleContent",
        description = "Writing the first message of a whistle to an organisation.",
        content = {
            StartWhistleContent(
                state = StartWhistleUiState(isLoadingOrganization = false, organizationName = "Example Newsroom", organizationActive = true, message = "Hello, I would like to report something that happened at work."),
                onBackClick = {},
                onMessageChange = {},
                onSendClick = {},
                onRetryLoadClick = {},
            )
        },
    ),
    Shot(
        flow = "onboarding",
        screen = "about-you",
        state = "default",
        composable = "com.nyx.nyxchat.ui.aboutyou.AboutYouContent",
        description = "The name page of the setup: a display name and a picture.",
        content = { AboutYouContent(displayName = "Alex", onDisplayNameChange = {}, onNext = {}) },
    ),
)

private typealias Models = Map<Class<out ViewModel>, ViewModel>

private fun stepUp(): PinStepUpPrompt = mock<PinStepUpPrompt>().also { whenever(it.state).thenReturn(MutableStateFlow(null)) }

private fun conversation(id: String, name: String, type: ConversationType, org: String? = null) = Conversation(
    id = id, name = name,
    participants = listOf(Participant("fake-user-$id", name, null, ParticipantRole.MEMBER, 0L, false)),
    lastMessage = null, unreadCount = 0, isPinned = false,
    createdAt = System.currentTimeMillis(), updatedAt = System.currentTimeMillis(),
    type = type, status = ConversationStatus.ACTIVE, avatarUrl = null, orgId = org,
)

private fun more(flow: String, screen: String, state: String, composable: String, description: String, models: Models = emptyMap(), content: @androidx.compose.runtime.Composable () -> Unit) = Shot(flow = flow, screen = screen, state = state, composable = composable, description = description, viewModels = models, content = content)

private fun createBackup(phase: CreateBackupPhase, media: Boolean = true): Models = mapOf(
    CreateBackupViewModel::class.java to mock<CreateBackupViewModel>().also {
        val prompt = stepUp()
        whenever(it.uiState).thenReturn(MutableStateFlow(CreateBackupUiState(includeMedia = media, phase = phase)))
        whenever(it.stepUp).thenReturn(prompt)
        whenever(it.events).thenReturn(emptyFlow())
    },
)

private fun restoreFile(state: RestoreFileUiState): Models = mapOf(
    RestoreFileViewModel::class.java to mock<RestoreFileViewModel>().also {
        whenever(it.uiState).thenReturn(MutableStateFlow(state))
        whenever(it.events).thenReturn(emptyFlow())
    },
)

private fun sendTransfer(phase: SendTransferPhase): Models = mapOf(
    SendTransferViewModel::class.java to mock<SendTransferViewModel>().also {
        val prompt = stepUp()
        whenever(it.uiState).thenReturn(MutableStateFlow(SendTransferUiState(phase)))
        whenever(it.stepUp).thenReturn(prompt)
    },
)

private fun restoreTransfer(state: RestoreTransferUiState): Models = mapOf(
    RestoreTransferViewModel::class.java to mock<RestoreTransferViewModel>().also {
        whenever(it.uiState).thenReturn(MutableStateFlow(state))
        whenever(it.events).thenReturn(emptyFlow())
    },
)

private fun storage(state: StorageUiState): Models = mapOf(
    StorageViewModel::class.java to mock<StorageViewModel>().also { whenever(it.uiState).thenReturn(MutableStateFlow(state)) },
)

private fun linked(state: LinkedDevicesUiState): Models = mapOf(
    LinkedDevicesViewModel::class.java to mock<LinkedDevicesViewModel>().also {
        val prompt = stepUp()
        whenever(it.uiState).thenReturn(MutableStateFlow(state))
        whenever(it.stepUp).thenReturn(prompt)
    },
)

private fun presence(state: PresenceUiState): Models = mapOf(
    PresenceCheckViewModel::class.java to mock<PresenceCheckViewModel>().also {
        val prompt = stepUp()
        whenever(it.uiState).thenReturn(MutableStateFlow(state))
        whenever(it.stepUp).thenReturn(prompt)
    },
)

private fun deleteAccount(state: DeleteAccountUiState): Models = mapOf(
    DeleteAccountViewModel::class.java to mock<DeleteAccountViewModel>().also {
        val prompt = stepUp()
        whenever(it.uiState).thenReturn(MutableStateFlow(state))
        whenever(it.stepUp).thenReturn(prompt)
    },
)

private fun biometrics(state: BiometricsUiState): Models = mapOf(
    BiometricsViewModel::class.java to mock<BiometricsViewModel>().also {
        whenever(it.uiState).thenReturn(MutableStateFlow(state))
        whenever(it.setupState).thenReturn(MutableStateFlow<OperationState<Unit>>(OperationState.Idle))
    },
)

private fun family(state: FamilyUiState): Models = mapOf(
    FamilySlotsViewModel::class.java to mock<FamilySlotsViewModel>().also { whenever(it.state).thenReturn(MutableStateFlow(state)) },
)

private fun callInfo(rows: List<CallLogRow>): Models = mapOf(
    CallInfoViewModel::class.java to mock<CallInfoViewModel>().also {
        whenever(it.conversationId).thenReturn("fake-conversation-alex")
        whenever(it.uiState).thenReturn(MutableStateFlow(CallInfoUiState(calls = rows, contact = conversation("fake-conversation-alex", "Alex", ConversationType.DIRECT), isLoaded = true)))
    },
    ChatCallViewModel::class.java to mock<ChatCallViewModel>().also {
        whenever(it.listed).thenReturn(MutableStateFlow(true))
        whenever(it.tor).thenReturn(MutableStateFlow(false))
        whenever(it.entry(any(), any(), any(), any())).thenReturn(ChatCallEntry.Ready)
    },
)

private fun whistlesTab(list: List<Conversation>): Models {
    val prompt = stepUp()
    val selection = mock<ConversationSelection>()
    val selectionState = MutableStateFlow(ConversationSelectionState())
    whenever(selection.state).thenReturn(selectionState)
    whenever(selection.stepUp).thenReturn(prompt)
    val model = mock<WhistlesViewModel>()
    whenever(model.uiState).thenReturn(MutableStateFlow(WhistlesUiState(filteredWhistles = list)))
    whenever(model.selection).thenReturn(selection)
    return mapOf(WhistlesViewModel::class.java to model)
}

private val demoWords = listOf("amber", "falcon", "river", "lantern", "orbit", "maple", "quartz", "velvet", "harbor", "willow", "copper", "meadow")
private fun demoPhrase() = RecoveryPhrase(IntArray(demoWords.size) { it }, demoWords)

private val demoOrg = OrgDetailUi(
    id = "o1", name = "Example Newsroom", description = "An independent newsroom taking tips from sources, in confidence.", logoUrl = null,
    verified = true, verificationMethod = null, verifiedOn = null, kind = "Media", topics = listOf("Workplace", "Health"), languages = listOf("en"),
    countries = listOf("DE"), responseTimeHint = "Usually within 2 days", active = true, policyUrl = "https://example.org/policy", website = "https://example.org", retentionDays = 90,
)

private fun phoneShell(tab: BottomNavItem, body: @androidx.compose.runtime.Composable (androidx.compose.ui.unit.Dp) -> Unit): @androidx.compose.runtime.Composable () -> Unit = {
    val bar = 24.dp
    Scaffold(
        containerColor = androidx.compose.ui.graphics.Color.Transparent,
        bottomBar = { BottomNavigation(currentScreen = tab, onNavigate = {}, badgeCount = 3, systemBarInset = bar) },
    ) { inner -> Box(Modifier.fillMaxSize().padding(top = bar)) { body(inner.calculateBottomPadding()) } }
}

private val nav = NavigationHandlerImpl()
private const val BK = "com.nyx.nyxchat.ui.backup"

private val moreShots = listOf(
    more(
        "onboarding",
        "appearance-setup",
        "default",
        "com.nyx.nyxchat.ui.appearance.AppearanceSetupScreen",
        "Choosing the light, dark or system look.",
        mapOf(AppearanceViewModel::class.java to mock<AppearanceViewModel>().also { whenever(it.mode).thenReturn(MutableStateFlow(ThemeMode.SYSTEM)) }),
    ) { AppearanceSetupScreen(nav) },
    more("settings", "create-backup", "form", "$BK.CreateBackupScreen", "Creating a backup file: the choice to include media.", createBackup(CreateBackupPhase.Form)) { CreateBackupScreen(nav) },
    more("settings", "create-backup", "phrase", "$BK.CreateBackupScreen", "The recovery phrase to write down.", createBackup(CreateBackupPhase.Phrase(demoPhrase()))) { CreateBackupScreen(nav) },
    more("settings", "create-backup", "confirm", "$BK.CreateBackupScreen", "Typing words of the phrase to show it was saved.", createBackup(CreateBackupPhase.Confirm(listOf(3, 7, 11)))) { CreateBackupScreen(nav) },
    more("settings", "create-backup", "working", "$BK.CreateBackupScreen", "The backup file is being written.", createBackup(CreateBackupPhase.Working(48_000_000))) { CreateBackupScreen(nav) },
    more("settings", "create-backup", "done", "$BK.CreateBackupScreen", "The backup file is saved.", createBackup(CreateBackupPhase.Done(BackupSummary(1_240, 5_320, 86, 48_000_000)))) { CreateBackupScreen(nav) },
    more("settings", "create-backup", "failed", "$BK.CreateBackupScreen", "The backup file could not be written.", createBackup(CreateBackupPhase.Failed(BackupFailure.Io()))) { CreateBackupScreen(nav) },
    more("onboarding", "restore-file", "pick-file", "$BK.RestoreFileScreen", "Restoring from a backup file: choosing the file.", restoreFile(RestoreFileUiState())) { RestoreFileScreen(nav) },
    more("onboarding", "restore-file", "passphrase", "$BK.RestoreFileScreen", "Typing the recovery phrase of the chosen file.", restoreFile(RestoreFileUiState(phase = RestoreFilePhase.Passphrase))) { RestoreFileScreen(nav) },
    more("onboarding", "restore-file", "wrong-passphrase", "$BK.RestoreFileScreen", "The phrase did not open the file.", restoreFile(RestoreFileUiState(phase = RestoreFilePhase.Passphrase, wrongPassphrase = true))) { RestoreFileScreen(nav) },
    more("onboarding", "restore-file", "restoring", "$BK.RestoreFileScreen", "The backup is being restored.", restoreFile(RestoreFileUiState(phase = RestoreFilePhase.Restoring(21_000_000)))) { RestoreFileScreen(nav) },
    more("settings", "send-transfer", "explainer", "com.nyx.nyxchat.ui.transfer.SendTransferScreen", "Moving the account to a new phone: the explanation on the old phone.", sendTransfer(SendTransferPhase.Explainer)) { SendTransferScreen(nav) },
    more("settings", "send-transfer", "qr", "com.nyx.nyxchat.ui.transfer.SendTransferScreen", "The code the new phone scans.", sendTransfer(SendTransferPhase.ShowingQr(qrBitmap("nyx-demo-transfer-q7Zk2mXv9L"), 84))) { SendTransferScreen(nav) },
    more("settings", "send-transfer", "enter-digits", "com.nyx.nyxchat.ui.transfer.SendTransferScreen", "Typing the six digits the new phone shows.", sendTransfer(SendTransferPhase.EnterDigits(0))) { SendTransferScreen(nav) },
    more("settings", "send-transfer", "sending", "com.nyx.nyxchat.ui.transfer.SendTransferScreen", "The account is going out to the new phone.", sendTransfer(SendTransferPhase.Sending(30_000_000))) { SendTransferScreen(nav) },
    more("onboarding", "restore-transfer", "connecting", "com.nyx.nyxchat.ui.transfer.RestoreTransferScreen", "The new phone connects to the old one.", restoreTransfer(RestoreTransferUiState(phase = RestoreTransferPhase.Connecting))) { RestoreTransferScreen(nav) },
    more("onboarding", "restore-transfer", "digits", "com.nyx.nyxchat.ui.transfer.RestoreTransferScreen", "The six digits to type on the old phone.", restoreTransfer(RestoreTransferUiState(phase = RestoreTransferPhase.ShowingDigits("482 915")))) { RestoreTransferScreen(nav) },
    more("onboarding", "restore-transfer", "receiving", "com.nyx.nyxchat.ui.transfer.RestoreTransferScreen", "The account is arriving.", restoreTransfer(RestoreTransferUiState(phase = RestoreTransferPhase.Receiving(30_000_000)))) { RestoreTransferScreen(nav) },
    more("onboarding", "restore-transfer", "old-phone-not-told", "com.nyx.nyxchat.ui.transfer.RestoreTransferScreen", "The account is restored but the old phone could not be told.", restoreTransfer(RestoreTransferUiState(phase = RestoreTransferPhase.OldPhoneNotTold))) { RestoreTransferScreen(nav) },
    more(
        "settings",
        "storage",
        "default",
        "com.nyx.nyxchat.ui.storage.StorageScreen",
        "What Nyx stores on the phone, by chat.",
        storage(
            StorageUiState(
                isLoading = false,
                usage = StorageUsage(
                    StorageTotals(18_000_000, 412_000_000, 9_000_000),
                    listOf(
                        ChatStorageUsage("c1", "Alex", ConversationType.DIRECT, 1_240, 250_000_000),
                        ChatStorageUsage("c2", "Weekend plans", ConversationType.GROUP, 860, 150_000_000),
                        ChatStorageUsage("c3", "Sam", ConversationType.DIRECT, 90, 12_000_000),
                    ),
                ),
                autoDelete = AutoDeletePeriod.DAYS_90,
            ),
        ),
    ) { StorageScreen(nav) },
    more("settings", "storage", "loading", "com.nyx.nyxchat.ui.storage.StorageScreen", "Storage while it is being counted.", storage(StorageUiState(isLoading = true))) { StorageScreen(nav) },
    more(
        "calls",
        "call-info",
        "default",
        "com.nyx.nyxchat.ui.calls.CallInfoScreen",
        "The calls with one contact.",
        callInfo(
            listOf(
                callRow("c1", "Alex", CallDirection.INCOMING, CallMedia.AUDIO, CallOutcome.MISSED, 12, null),
                callRow("c2", "Alex", CallDirection.OUTGOING, CallMedia.VIDEO, CallOutcome.ANSWERED, 60 * 30, 1_284),
                callRow("c3", "Alex", CallDirection.INCOMING, CallMedia.AUDIO, CallOutcome.ANSWERED, 60 * 52, 312),
            ),
        ),
    ) { CallInfoScreen(nav) },
    more(
        "settings",
        "linked-devices",
        "default",
        "com.nyx.nyxchat.ui.settings.LinkedDevicesScreen",
        "The devices linked to the account.",
        linked(LinkedDevicesUiState(devices = listOf(LinkedDeviceRow("d1", "Alex's laptop", "desktop", false), LinkedDeviceRow("d2", "Tablet", "android", true)))),
    ) { LinkedDevicesScreen(nav) },
    more("settings", "linked-devices", "empty", "com.nyx.nyxchat.ui.settings.LinkedDevicesScreen", "No device is linked yet.", linked(LinkedDevicesUiState())) { LinkedDevicesScreen(nav) },
    more("settings", "linked-devices", "no-subscription", "com.nyx.nyxchat.ui.settings.LinkedDevicesScreen", "Linking is refused: it needs a subscription.", linked(LinkedDevicesUiState(refusal = LinkRefusal.NO_SUBSCRIPTION))) { LinkedDevicesScreen(nav) },
    more("onboarding", "biometrics", "default", "com.nyx.nyxchat.ui.biometrics.BiometricsScreen", "Offering to unlock with a fingerprint or face.", biometrics(BiometricsUiState())) { BiometricsScreen(nav) },
    more("onboarding", "biometrics", "failed", "com.nyx.nyxchat.ui.biometrics.BiometricsScreen", "Biometric unlock could not be set up on this phone.", biometrics(BiometricsUiState(enrolFailed = true, enrolUnsupported = true))) { BiometricsScreen(nav) },
    more("settings", "family-slots", "default", "com.nyx.nyxchat.ui.settings.family.FamilySlotsScreen", "The codes of a family plan.", family(FamilyUiState(codes = listOf("fake-code-one", "fake-code-two")))) { FamilySlotsScreen(nav) },
    more("settings", "family-slots", "empty", "com.nyx.nyxchat.ui.settings.family.FamilySlotsScreen", "A family plan with no codes yet.", family(FamilyUiState())) { FamilySlotsScreen(nav) },
    more("settings", "presence-check", "off", "com.nyx.nyxchat.ui.presence.PresenceCheckScreen", "The presence check, turned off.", presence(PresenceUiState())) { PresenceCheckScreen(nav) },
    more("settings", "presence-check", "on", "com.nyx.nyxchat.ui.presence.PresenceCheckScreen", "The presence check, turned on with its next deadline.", presence(PresenceUiState(enabled = true, interval = PresenceInterval.DAYS_7, deadlineWallMs = System.currentTimeMillis() + 5 * 86_400_000L))) { PresenceCheckScreen(nav) },
    more("settings", "delete-account", "default", "com.nyx.nyxchat.ui.account.DeleteAccountScreen", "Deleting the account: what happens.", deleteAccount(DeleteAccountUiState())) { DeleteAccountScreen(nav) },
    more("settings", "delete-account", "failed", "com.nyx.nyxchat.ui.account.DeleteAccountScreen", "Deleting the account did not finish.", deleteAccount(DeleteAccountUiState(failed = true))) { DeleteAccountScreen(nav) },
    more("whistles", "org-detail", "default", "com.nyx.nyxchat.ui.whistles.directory.OrgDetailContent", "One organisation: who it is, how it was verified and the way to write to it.") { OrgDetailContent(OrgDetailUiState(isLoading = false, organization = demoOrg), {}, {}, {}, {}, {}, {}) },
    more("whistles", "org-detail", "inactive", "com.nyx.nyxchat.ui.whistles.directory.OrgDetailContent", "An organisation that does not take whistles now.") { OrgDetailContent(OrgDetailUiState(isLoading = false, organization = demoOrg.copy(active = false)), {}, {}, {}, {}, {}, {}) },
    more("whistles", "org-detail", "error", "com.nyx.nyxchat.ui.whistles.directory.OrgDetailContent", "The organisation could not be loaded.") { OrgDetailContent(OrgDetailUiState(isLoading = false, error = WhistleError.NETWORK), {}, {}, {}, {}, {}, {}) },
    more("global", "share-target", "default", "com.nyx.nyxchat.ui.share.ShareTargetContent", "Choosing a chat to share something to.") {
        ShareTargetContent(
            ShareTargetUiState(isLoading = false, targets = ShareTargets(listOf(conversation("a", "Alex", ConversationType.DIRECT), conversation("s", "Sam", ConversationType.DIRECT), conversation("g", "Weekend plans", ConversationType.GROUP)), emptyList())),
            {},
            {},
            {},
        )
    },
    more("global", "share-target", "empty", "com.nyx.nyxchat.ui.share.ShareTargetContent", "Nothing to share to yet.") { ShareTargetContent(ShareTargetUiState(isLoading = false), {}, {}, {}) },
    more("settings", "tor-settings", "default", "com.nyx.nyxchat.ui.settings.tor.TorSettingsContent", "How Nyx connects: the privacy level and the Tor route.") {
        TorSettingsContent(TorSettingsUiState(torForAllAvailable = true), onBack = {}, onUseSnowflake = {}, onPrivacyLevelSelected = {}, onAdvancedClick = {})
    },
    more(
        "home",
        "whistles-tab",
        "default",
        "com.nyx.nyxchat.ui.whistles.WhistlesScreen",
        "The whistles tab: the conversations with organisations.",
        whistlesTab(listOf(conversation("w1", "Example Newsroom", ConversationType.WHISTLE, "o1"), conversation("w2", "Sample Workers Union", ConversationType.WHISTLE, "o2"))),
        content = phoneShell(BottomNavItem.WHISTLES) { pad -> WhistlesScreen(nav, bottomContentPadding = pad) },
    ),
    more(
        "home",
        "whistles-tab",
        "empty",
        "com.nyx.nyxchat.ui.whistles.WhistlesScreen",
        "The whistles tab before any whistle was started.",
        whistlesTab(emptyList()),
        content = phoneShell(BottomNavItem.WHISTLES) { pad -> WhistlesScreen(nav, bottomContentPadding = pad) },
    ),
    Shot(
        flow = "contacts-invites",
        screen = "new-contact-list",
        state = "default",
        composable = "com.nyx.nyxchat.ui.newcontact.NewContactScreen",
        description = "Starting a chat: the contacts, grouped by letter.",
        viewModels = mapOf(NewContactViewModel::class.java to newContact(ContactFilter.CONTACTS), QrGenerateViewModel::class.java to qrGenerate(QrGenerateUiState()), QrScanViewModel::class.java to qrScan(QrScanUiState())),
        content = { NewContactScreen(nav) },
    ),
    Shot(
        flow = "contacts-invites",
        screen = "new-contact-list",
        state = "selected",
        composable = "com.nyx.nyxchat.ui.newcontact.NewContactScreen",
        description = "Starting a chat: a contact is picked and the Start button shows.",
        viewModels = mapOf(NewContactViewModel::class.java to newContact(ContactFilter.CONTACTS, selected = true), QrGenerateViewModel::class.java to qrGenerate(QrGenerateUiState()), QrScanViewModel::class.java to qrScan(QrScanUiState())),
        content = { NewContactScreen(nav) },
    ),
)

private val earlierShots: List<Shot> = extraShots + listOf(
    composerShot("recording", 5, locked = false),
    composerShot("recording-locked", 6, locked = true),
    newContactShot("show", "Showing the QR code of the account to a new contact, with its one-time word code below.", ContactFilter.GENERATE_CODE, shownCode()),
    newContactShot("show-loading", "The own code while it is being made.", ContactFilter.GENERATE_CODE, QrGenerateUiState(isGeneratingQrCode = true)),
    newContactShot("show-error", "The own code could not be made: the message and the retry button.", ContactFilter.GENERATE_CODE),
    newContactShot("scan-permission", "Scanning a contact's QR code: the camera asks for permission first.", ContactFilter.SCAN_CODE),
    newContactShot("scan-denied", "Scanning a contact's QR code with the camera permission refused for good.", ContactFilter.SCAN_CODE, scan = QrScanUiState(cameraPermissionState = CameraPermissionState.PERMANENTLY_DENIED, hasRequestedPermission = true)),
    newContactShot("scan-no-camera", "Scanning on a phone without a usable camera: the empty frame and the way to type a code.", ContactFilter.SCAN_CODE, scan = QrScanUiState(hasCameraHardware = false, error = QrScanError.NO_CAMERA)),
    newContactShot("scan-invalid", "Scanning a code that is not a Nyx connection code.", ContactFilter.SCAN_CODE, scan = QrScanUiState(hasCameraHardware = false, error = QrScanError.INVALID_FORMAT)),
    Shot(
        flow = "contacts-invites",
        screen = "one-time-word-code",
        state = "enter",
        composable = "com.nyx.nyxchat.ui.qrscan.CodeEntrySheet",
        description = "The sheet where a one-time word code and an optional note are typed before the request is sent.",
        content = { CodeEntrySheet(state = CodeEntryState(), preview = { null }, onSubmit = { _, _ -> }, onDismiss = {}) },
    ),
    Shot(
        flow = "contacts-invites",
        screen = "one-time-word-code",
        state = "enter-error",
        composable = "com.nyx.nyxchat.ui.qrscan.CodeEntrySheet",
        description = "The word code sheet after a send that the mediator refused.",
        content = { CodeEntrySheet(state = CodeEntryState(problem = CodeEntryProblem.Invalid), preview = { null }, onSubmit = { _, _ -> }, onDismiss = {}) },
    ),
    paywallShot("plans", "The subscription plans with the trial offer.", PaywallUiState(reason = PaywallReason.SETTINGS, loading = false, choices = allPlans, canBuy = true)),
    paywallShot("arrival", "The paywall a new account meets first, with the way to carry on free.", PaywallUiState(reason = PaywallReason.ARRIVAL, loading = false, choices = allPlans, canBuy = true)),
    paywallShot("group", "The paywall opened by starting a group.", PaywallUiState(reason = PaywallReason.GROUP, loading = false, choices = allPlans, canBuy = true)),
    paywallShot("call", "The paywall opened by placing a call.", PaywallUiState(reason = PaywallReason.CALL, loading = false, choices = allPlans, canBuy = true)),
    paywallShot("loading", "The paywall while the store's plans load.", PaywallUiState(reason = PaywallReason.SETTINGS, loading = true)),
    paywallShot("store-unavailable", "The paywall when the store cannot be reached.", PaywallUiState(reason = PaywallReason.SETTINGS, loading = false, notice = PaywallNotice.PLAY_UNAVAILABLE)),
    paywallShot("pending", "The paywall while a purchase waits for the store to confirm it.", PaywallUiState(reason = PaywallReason.SETTINGS, loading = false, choices = allPlans, canBuy = true, notice = PaywallNotice.PENDING)),
    callsShot(
        "default",
        "The calls tab: the call log, newest first.",
        listOf(
            callRow("c1", "Alex", CallDirection.INCOMING, CallMedia.AUDIO, CallOutcome.MISSED, 12, null),
            callRow("c2", "Sam", CallDirection.OUTGOING, CallMedia.VIDEO, CallOutcome.ANSWERED, 95, 1_284),
            callRow("c3", "Robin", CallDirection.INCOMING, CallMedia.AUDIO, CallOutcome.ANSWERED, 60 * 26, 312),
            callRow("c4", "Kai", CallDirection.OUTGOING, CallMedia.AUDIO, CallOutcome.DECLINED, 60 * 30, null),
            callRow("c5", "Alex", CallDirection.OUTGOING, CallMedia.VIDEO, CallOutcome.CANCELLED, 60 * 50, null),
            callRow("c6", "Sam", CallDirection.INCOMING, CallMedia.AUDIO, CallOutcome.ANSWERED, 60 * 77, 45),
        ),
    ),
    callsShot("empty", "The calls tab before any call was made or received.", emptyList()),
    groupCallShot("active", "A group call: a tile per participant with name, mute and speaking marks, and the call controls.", sharer = null),
    groupCallShot("screen-share", "A group call where one participant shares a screen.", sharer = "p3"),
)

internal val phoneShots: List<Shot> = if (System.getenv("NYX_EXPORT_NEW_ONLY") != null) moreShots else earlierShots + moreShots
