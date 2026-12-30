package com.nyx.nyxchat.ui.theme

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit

enum class ButtonSize(
    val height: Dp,
    val textStyle: TextStyle,
    val horizontalPadding: Dp,
    val verticalPadding: Dp,
    val iconSize: Dp,
    val minTextSize: TextUnit,
) {
    Large(
        Dimensions.buttonHeightLarge,
        ButtonLabelLarge,
        Dimensions.buttonPaddingHorizontalLarge,
        Dimensions.buttonPaddingVerticalLarge,
        Dimensions.iconSizeMedium,
        ButtonLabelMinSize,
    ),
    Medium(
        Dimensions.buttonHeightMedium,
        ButtonLabelMedium,
        Dimensions.buttonPaddingHorizontalMedium,
        Dimensions.buttonPaddingVerticalMedium,
        Dimensions.iconSizeMedium,
        ButtonLabelMinSize,
    ),
    Small(
        Dimensions.buttonHeightSmall,
        ButtonLabelSmall,
        Dimensions.buttonPaddingHorizontalSmall,
        Dimensions.buttonPaddingVerticalSmall,
        Dimensions.iconSizeSmall,
        ButtonLabelMinSize,
    ),

    /** The button of a desktop window, which a pointer aims at. */
    Window(
        Dimensions.buttonHeightSmall,
        ButtonLabelWindow,
        Dimensions.buttonPaddingHorizontalWindow,
        Dimensions.buttonPaddingVerticalWindow,
        Dimensions.iconSizeSmall,
        ButtonLabelMinSize,
    ),
    Chip(
        Dimensions.chipHeight + Dimensions.buttonRingInset * 2,
        Typography.titleMedium,
        Dimensions.chipHorizontalPadding,
        Dimensions.chipVerticalPadding,
        Dimensions.iconSizeSmall,
        ChipLabelMinSize,
    ),
}
