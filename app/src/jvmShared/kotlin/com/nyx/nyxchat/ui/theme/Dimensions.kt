package com.nyx.nyxchat.ui.theme

import androidx.compose.ui.unit.dp

/**
 * Standardized dimensions used throughout the app
 */
object Dimensions {
    // Spacing
    val spacingXSmall = 4.dp
    val spacingSmall = 8.dp
    val spacingMedium = 16.dp
    val spacingLarge = 24.dp
    val spacingXLarge = 32.dp

    // Vertical gaps between text elements
    /** Title to subtitle, an option or row label to its caption, a field label to its helper. */
    val textGapTight = 4.dp

    /** Heading or subtitle to paragraph. */
    val textGap = 8.dp

    /** Paragraph to paragraph. */
    val paragraphGap = 12.dp

    /** Section to section, and a modal's text block to its buttons. */
    val sectionGap = 24.dp

    /** Side margins of the bottom action bar and of the onboarding screens around it. */
    val bottomActionHorizontal = 40.dp

    /** Gap between the bottom action bar and the navigation bar or the keyboard. */
    val bottomActionBottom = 24.dp

    // Padding
    val paddingSmall = 8.dp
    val paddingMedium = 16.dp
    val paddingLarge = 24.dp
    val paddingXLarge = 32.dp

    // Standard screen padding
    val screenPaddingHorizontal = 30.dp

    // Glyph sized to sit inline with 12sp text (the lock in the encryption notice)
    val iconSizeInline = 12.dp
    val iconSizeSmall = 20.dp
    val iconSizeMedium = 24.dp
    val iconSizeLarge = 48.dp

    // Corner radius
    val cornerRadiusSmall = 4.dp
    val cornerRadiusMedium = 8.dp
    val cornerRadiusLarge = 10.dp
    val cornerRadiusXLarge = 16.dp

    // Border widths
    val borderWidthThin = 1.dp
    val borderWidthMedium = 2.dp
    val borderWidthThick = 3.dp

    // Avatar sizes
    val avatarSizeMedium = 60.dp
    val avatarSizeLarge = 80.dp

    // Message bubble
    // Fixed width of a bubble that carries media
    val messageBubbleMaxWidth = 280.dp

    // A text bubble leaves this much of the row free on the side opposite its own, up to the cap
    val bubbleOppositeGutter = 48.dp
    val bubbleMaxWidthCap = 480.dp
    val messageBubblePadding = 12.dp

    // The view-once row is already minTouchTarget tall, so the bubble adds none above and below it.
    val compactBubbleInsetY = 0.dp

    // Gap between two consecutive messages from the same sender.
    val messageRowSpacing = 4.dp

    // Height of a reaction chip, inside its ring.
    val reactionChipHeight = 20.dp
    val reactionChipPadding = 6.dp

    // How far a reaction strip sits in from the bubble edge it is aligned to.
    val reactionStripInset = 8.dp

    // Touch height of a reaction chip, which looks reactionChipHeight tall.
    val reactionChipHitHeight = 48.dp

    // The screen margin a reaction row must not cross.
    val reactionRowScreenMargin = 16.dp

    // Gap above the first message of a new run, between the two bubbles.
    val messageRunGap = 12.dp

    // Around a date separator.
    val messageGroupSpacing = 16.dp

    // Side gutter inside the encryption notice, which is centred copy rather than a message
    // bubble. Deliberately not paddingXLarge (32).
    val messageSystemHorizontalPadding = 40.dp

    // Air above the topmost row of the chat list, and room under the last message for the glass
    // input footer the list scrolls behind
    val chatListTopPadding = 20.dp
    val chatListBottomPadding = 100.dp

    // Chat composer, attachments (docs/protocols/attachments.md, "On the device"). The 24dp "+" attach control sits this far
    // from the start edge of the composer pill. Its glyph is iconSizeMedium.
    val composerAttachInset = 14.dp

    // Voice recording in the composer (docs/protocols/attachments.md, "On the device"): the red dot before the time
    // the pill shows while recording, and how far a held mic is slid towards the start edge to
    // cancel the recording.
    val composerRecordingDotSize = 8.dp
    val composerVoiceCancelDistance = 96.dp

    // How far a held mic is slid up to lock the recording, and the pill that waits above it. The pill is a circle
    // once it has shortened by the lock distance, so its bottom end keeps pace with the finger.
    val composerVoiceLockDistance = 80.dp
    val composerVoiceLockPillWidth = 30.dp
    val composerVoiceLockPillHeight = 110.dp

    // The most room a selection chip gives a picked item's name before it is cut with an ellipsis,
    // so a long file name does not push the chip past the strip.
    val attachmentChipLabelMaxWidth = 160.dp

    // In-app camera (docs/protocols/attachments.md, "On the device"): the shutter ring, the white disc
    // inside it, and the air under the control bar.
    val cameraShutterSize = 72.dp
    val cameraShutterInnerSize = 60.dp
    val cameraControlsBottomPadding = 40.dp

    // In-app camera, video mode (docs/protocols/attachments.md, "On the device"): the record control keeps the
    // shutter's ring and disc, and while it records the disc becomes a stop square of this size;
    // the dot beside the elapsed time.
    val cameraRecordStopSize = 28.dp
    val cameraRecordingDotSize = 8.dp

    // Corner of a picture tile inside the bubble: one step under the bubble's own 16.dp corner, so
    // the inset reads as a frame rather than a second bubble.
    val attachmentTileCornerRadius = 12.dp

    // Gap between the cells of an album, in the bubble's own width: a hairline of bubble color, as
    // Telegram and Signal draw it, not a second layer of padding.
    val attachmentAlbumGap = 2.dp

    // The tallest a single picture or video grows in a bubble; a taller one gets narrower instead.
    val attachmentMediaMaxHeight = 360.dp

    // The dots under an album that has more than one page: a dot is a mark, not a control, since
    // the swipe and the screen reader's page actions move the pages.
    val attachmentAlbumDotSize = 6.dp

    // Glyph in the middle of a picture tile: the play triangle over a video poster, the download
    // arrow over an image that is not here yet. Larger than iconSizeMedium, so it reads over a photo.
    val attachmentOverlayIconSize = 32.dp

    // Blur radius over a thumbnail placeholder, which is at most 128 px scaled up to the tile
    val attachmentThumbnailBlur = 8.dp

    // Progress ring over a transferring tile, and its stroke
    val attachmentProgressSize = 40.dp
    val attachmentProgressStroke = 3.dp

    // Icon tile at the start of a file card, and the glyph inside it
    val attachmentFileIconTile = 40.dp
    val attachmentFileIconSize = 22.dp

    // Voice note: the track under the play button and the least width the control needs
    val attachmentVoiceTrackHeight = 4.dp
    val attachmentVoiceMinWidth = 200.dp

    // Voice note waveform: the height of the loudest bar, each bar's width, and the least height a
    // bar keeps so silence still reads as a dot on the track
    val attachmentWaveformHeight = 24.dp
    val attachmentWaveformBarWidth = 3.dp
    val attachmentWaveformBarMinHeight = 2.dp

    // Bottom navigation
    val bottomNavHeight = 68.dp

    // Breathing room added on top of the bottom bar height, for tab content that
    // deliberately draws behind the translucent bar (lists and the FAB)
    val bottomBarContentSpacing = 20.dp
    val bottomBarFabSpacing = 30.dp

    // Minimum accessible touch target (Material 3 / WCAG)
    val minTouchTarget = 48.dp

    // Horizontal padding shared by list rows, headers and screen content
    val contentPaddingHorizontal = 20.dp

    // List rows
    val listItemVerticalPadding = 12.dp
    val listItemSpacing = 16.dp
    val avatarSizeListItem = 48.dp

    // Chat list row avatar corner, shared by the person/group avatar and the
    // whistle logo so every row's image sits in the same shape
    val avatarCornerRadiusListItem = 15.dp

    // Bottom sheet / modal chrome
    val modalCornerRadius = 20.dp

    // Chat header avatar
    val avatarSizeChatHeader = 36.dp

    // Chat header avatar corner, shared by the person/group avatar and the whistle logo
    val avatarCornerRadiusChatHeader = 12.dp

    // Cap for a scrollable list inside a bottom sheet, so the sheet's title and footer action
    // stay on screen no matter how many rows there are
    val sheetListMaxHeight = 320.dp

    // Status glyph sitting inline with 12sp metadata text (muted marker on a chat row)
    val statusIconSize = 14.dp

    // Chats / Whistles tab.
    // Vertical padding of the header row around the tab title: the roomy value while the tab is
    // empty, the compact one once a list sits beneath it and the title shrinks. Kept apart from the unrelated 10.dp / 20.dp tokens above.
    val tabHeaderVerticalPadding = 20.dp
    val tabHeaderVerticalPaddingCompact = 10.dp

    // Air above the first row of a tab's conversation list.
    val tabListTopPadding = 10.dp

    // Empty state: gutter around the glyph-and-copy block, and the gap between its lines.
    // SearchEmptyState draws the same block and can adopt these too.
    val emptyStatePadding = 40.dp
    val emptyStateSpacing = 12.dp

    // Settings tab
    // Gap between a section heading and the glass card beneath it
    val settingsSectionHeaderSpacing = 10.dp

    // A settings row is at least this tall, which also satisfies the 48dp touch target
    val settingsRowMinHeight = 56.dp
    val settingsRowVerticalPadding = 12.dp
    val settingsRowHorizontalPadding = 16.dp

    // Avatar on the settings profile card. Between avatarSizeMedium (60) and avatarSizeLarge
    // (80) so the name and the inline edit control sit on one line beside it.
    val settingsProfileAvatarSize = 72.dp

    // Trailing chevron / status glyph on a settings row
    val settingsRowTrailingIconSize = 18.dp

    // The thin line of a progress card in settings, such as the move of the chats to mailboxes
    val settingsProgressTrackHeight = 4.dp

    // Whistles — organisation directory, detail and the open-a-whistle form.
    // Logo on a directory row. Same 48.dp as avatarSizeListItem, named separately because an
    // organisation logo is artwork supplied by the organisation rather than a generated avatar.
    val orgLogoSize = 48.dp

    // Logo at the top of the organisation detail screen.
    val orgLogoSizeLarge = 72.dp

    // Verified badge sitting inline with the organisation name.
    val orgVerifiedBadgeSize = 16.dp

    // Category / language filter chip. 32.dp tall matches ContactFilterButton; the row absorbs
    // the rest of the 48.dp touch target through its own vertical padding.
    val chipHeight = 32.dp
    val chipHorizontalPadding = 12.dp
    val chipVerticalPadding = 6.dp
    val chipSpacing = 8.dp

    // Status / notice banner across the top of a conversation. Same 36.dp as ErrorBanner and
    // NoInternetBanner so the three read as one family.
    val bannerMinHeight = 36.dp
    val bannerHorizontalPadding = 16.dp

    // Small status pill on a whistle row ("Waiting", "Closed").
    val statusChipHorizontalPadding = 8.dp
    val statusChipVerticalPadding = 2.dp

    // PIN entry screens (login, setup, change PIN, duress PIN, the step-up prompt): one layout,
    // PinEntryBody, so every key and every title sits in the same place.
    // Not the nearest spacing token: the generic 32.dp/16.dp rungs are close enough to look
    // deliberate and wrong enough to be visible against the design.
    val pinScreenGutter = 40.dp
    val pinScreenTopPadding = 20.dp
    val pinScreenBottomPadding = 40.dp
    val pinTitleSubtitleGap = 10.dp
    val pinSubtitleInputGap = 40.dp

    // PIN keypad: the largest key and the gap between keys. The keypad shrinks both
    // together on a short screen, down to minTouchTarget for the key.
    val pinKeyMaxSize = 72.dp
    val pinKeyGap = 25.dp

    // The widest a single column of content runs on a wide screen (a tablet, a phone turned
    // sideways): the PIN, onboarding and settings columns centre at this width.
    val contentMaxWidth = 600.dp

    // The square that holds a QR code (Generate) or the camera (Scan): same width, inset and corners on both tabs.
    val qrSquareMaxWidth = 380.dp
    val qrSquareHorizontalPadding = 32.dp
    val qrSquareCornerRadius = 24.dp

    // Button sizes (ButtonSize): the height is the whole control, ring included.
    val buttonHeightLarge = 62.dp
    val buttonHeightMedium = 56.dp
    val buttonHeightSmall = 48.dp
    val buttonPaddingHorizontalLarge = 28.dp
    val buttonPaddingHorizontalMedium = 20.dp
    val buttonPaddingHorizontalSmall = 16.dp
    val buttonPaddingHorizontalWindow = 24.dp
    val buttonPaddingVerticalLarge = 9.dp
    val buttonPaddingVerticalMedium = 12.dp
    val buttonPaddingVerticalSmall = 10.dp
    val buttonPaddingVerticalWindow = 9.dp
    val buttonRingInset = 4.dp
    val buttonIconGap = 10.dp
    val buttonGap = 12.dp
}
