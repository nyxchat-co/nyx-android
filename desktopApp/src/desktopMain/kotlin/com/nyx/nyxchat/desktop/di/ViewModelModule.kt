package com.nyx.nyxchat.desktop.di

import androidx.lifecycle.ViewModel
import com.nyx.nyxchat.ui.appearance.AppearanceViewModel
import com.nyx.nyxchat.ui.archive.ArchivedChatsViewModel
import com.nyx.nyxchat.ui.attachmentviewer.AttachmentViewerViewModel
import com.nyx.nyxchat.ui.chat.ChatCallViewModel
import com.nyx.nyxchat.ui.chat.ChatPayViewModel
import com.nyx.nyxchat.ui.chat.ChatViewModel
import com.nyx.nyxchat.ui.chat.ChatViewerRequestsViewModel
import com.nyx.nyxchat.ui.chat.DoubleTapViewModel
import com.nyx.nyxchat.ui.chat.WhistleVoiceWarningViewModel
import com.nyx.nyxchat.ui.chat.pins.MessagePinsViewModel
import com.nyx.nyxchat.ui.chat.reactions.MessageReactionsViewModel
import com.nyx.nyxchat.ui.chat.reminder.NoteRemindersViewModel
import com.nyx.nyxchat.ui.chat.schedule.ScheduledSendViewModel
import com.nyx.nyxchat.ui.chat.selection.ForwardPickerViewModel
import com.nyx.nyxchat.ui.chat.selection.MessageSelectionViewModel
import com.nyx.nyxchat.ui.chats.ChatMoveBannerViewModel
import com.nyx.nyxchat.ui.chats.HistoryBannerViewModel
import com.nyx.nyxchat.ui.chats.ChatsViewModel
import com.nyx.nyxchat.ui.chats.StandardReturnViewModel
import com.nyx.nyxchat.ui.call.CallViewModel
import com.nyx.nyxchat.ui.calls.CallInfoViewModel
import com.nyx.nyxchat.ui.calls.CallsViewModel
import com.nyx.nyxchat.ui.contactinfo.ContactInfoViewModel
import com.nyx.nyxchat.ui.duress.DuressPinDroppedViewModel
import com.nyx.nyxchat.ui.duress.DuressPinViewModel
import com.nyx.nyxchat.ui.gcall.ChatGroupCallViewModel
import com.nyx.nyxchat.ui.gcall.GroupCallViewModel
import com.nyx.nyxchat.ui.groupmembers.GroupMembersViewModel
import com.nyx.nyxchat.ui.groupmembers.NewGroupViewModel
import com.nyx.nyxchat.ui.hidden.HiddenChatsViewModel
import com.nyx.nyxchat.ui.hidden.HiddenCodeViewModel
import com.nyx.nyxchat.ui.login.LogInViewModel
import com.nyx.nyxchat.ui.media.ConversationMediaViewModel
import com.nyx.nyxchat.ui.pinsetup.ChangePinViewModel
import com.nyx.nyxchat.ui.pinsetup.PinSetupViewModel
import com.nyx.nyxchat.ui.pinsetup.PostPinRouteViewModel
import com.nyx.nyxchat.ui.privacylevel.PrivacyLevelSetupViewModel
import com.nyx.nyxchat.ui.settings.SettingsViewModel
import com.nyx.nyxchat.ui.settings.UnlinkDeviceViewModel
import com.nyx.nyxchat.ui.settings.tor.TorSettingsViewModel
import com.nyx.nyxchat.ui.toroffer.StandardOfferViewModel
import com.nyx.nyxchat.ui.transfer.LinkJoinViewModel
import com.nyx.nyxchat.ui.welcome.WelcomeRestoreViewModel
import com.nyx.nyxchat.ui.welcome.WelcomeViewModel
import com.nyx.nyxchat.ui.AppBannersViewModel
import com.nyx.nyxchat.ui.backup.SupersededViewModel
import com.nyx.nyxchat.ui.devices.MainReplacedViewModel
import com.nyx.nyxchat.ui.paywall.PlansBackBannerViewModel
import com.nyx.nyxchat.ui.paywall.SubscriptionBannerViewModel
import com.nyx.nyxchat.ui.update.ClockFaultViewModel
import dagger.Binds
import dagger.Module
import dagger.multibindings.ClassKey
import dagger.multibindings.IntoMap

@Module
interface ViewModelModule {
    @Binds
    @IntoMap
    @ClassKey(PostPinRouteViewModel::class)
    fun postPinRoute(viewModel: PostPinRouteViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(WelcomeRestoreViewModel::class)
    fun welcomeRestore(viewModel: WelcomeRestoreViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(WelcomeViewModel::class)
    fun welcome(viewModel: WelcomeViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(ChatsViewModel::class)
    fun chats(viewModel: ChatsViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(ChatCallViewModel::class)
    fun chatCall(viewModel: ChatCallViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(CallsViewModel::class)
    fun calls(viewModel: CallsViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(CallInfoViewModel::class)
    fun callInfo(viewModel: CallInfoViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(LogInViewModel::class)
    fun logIn(viewModel: LogInViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(PinSetupViewModel::class)
    fun pinSetup(viewModel: PinSetupViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(PrivacyLevelSetupViewModel::class)
    fun privacyLevelSetup(viewModel: PrivacyLevelSetupViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(LinkJoinViewModel::class)
    fun linkJoin(viewModel: LinkJoinViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(ChatViewerRequestsViewModel::class)
    fun chatViewerRequests(viewModel: ChatViewerRequestsViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(ChatPayViewModel::class)
    fun chatPay(viewModel: ChatPayViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(DoubleTapViewModel::class)
    fun doubleTap(viewModel: DoubleTapViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(WhistleVoiceWarningViewModel::class)
    fun whistleVoiceWarning(viewModel: WhistleVoiceWarningViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(MessagePinsViewModel::class)
    fun messagePins(viewModel: MessagePinsViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(MessageReactionsViewModel::class)
    fun messageReactions(viewModel: MessageReactionsViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(NoteRemindersViewModel::class)
    fun noteReminders(viewModel: NoteRemindersViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(ScheduledSendViewModel::class)
    fun scheduledSend(viewModel: ScheduledSendViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(ForwardPickerViewModel::class)
    fun forwardPicker(viewModel: ForwardPickerViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(MessageSelectionViewModel::class)
    fun messageSelection(viewModel: MessageSelectionViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(CallViewModel::class)
    fun call(viewModel: CallViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(GroupCallViewModel::class)
    fun groupCall(viewModel: GroupCallViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(ChatGroupCallViewModel::class)
    fun chatGroupCall(viewModel: ChatGroupCallViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(ChatViewModel::class)
    fun chat(viewModel: ChatViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(UnlinkDeviceViewModel::class)
    fun unlinkDevice(viewModel: UnlinkDeviceViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(AttachmentViewerViewModel::class)
    fun attachmentViewer(viewModel: AttachmentViewerViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(ArchivedChatsViewModel::class)
    fun archivedChats(viewModel: ArchivedChatsViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(HiddenChatsViewModel::class)
    fun hiddenChats(viewModel: HiddenChatsViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(AppearanceViewModel::class)
    fun appearance(viewModel: AppearanceViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(DuressPinViewModel::class)
    fun duressPin(viewModel: DuressPinViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(DuressPinDroppedViewModel::class)
    fun duressPinDropped(viewModel: DuressPinDroppedViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(HiddenCodeViewModel::class)
    fun hiddenCode(viewModel: HiddenCodeViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(ChangePinViewModel::class)
    fun changePin(viewModel: ChangePinViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(SettingsViewModel::class)
    fun settings(viewModel: SettingsViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(TorSettingsViewModel::class)
    fun torSettings(viewModel: TorSettingsViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(ConversationMediaViewModel::class)
    fun conversationMedia(viewModel: ConversationMediaViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(GroupMembersViewModel::class)
    fun groupMembers(viewModel: GroupMembersViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(NewGroupViewModel::class)
    fun newGroup(viewModel: NewGroupViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(ContactInfoViewModel.Factory::class)
    fun contactInfoFactory(factory: ContactInfoViewModel.Factory): Any

    @Binds
    @IntoMap
    @ClassKey(AppBannersViewModel::class)
    fun appBanners(viewModel: AppBannersViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(SupersededViewModel::class)
    fun superseded(viewModel: SupersededViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(MainReplacedViewModel::class)
    fun mainReplaced(viewModel: MainReplacedViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(SubscriptionBannerViewModel::class)
    fun subscriptionBanner(viewModel: SubscriptionBannerViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(PlansBackBannerViewModel::class)
    fun plansBackBanner(viewModel: PlansBackBannerViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(ClockFaultViewModel::class)
    fun clockFault(viewModel: ClockFaultViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(ChatMoveBannerViewModel::class)
    fun chatMoveBanner(viewModel: ChatMoveBannerViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(HistoryBannerViewModel::class)
    fun historyBanner(viewModel: HistoryBannerViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(StandardReturnViewModel::class)
    fun standardReturn(viewModel: StandardReturnViewModel): ViewModel

    @Binds
    @IntoMap
    @ClassKey(StandardOfferViewModel::class)
    fun standardOffer(viewModel: StandardOfferViewModel): ViewModel
}
