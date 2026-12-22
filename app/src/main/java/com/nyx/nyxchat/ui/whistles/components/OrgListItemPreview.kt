package com.nyx.nyxchat.ui.whistles.components

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.nyx.nyxchat.domain.model.ConversationStatus
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.theme.MyApplicationTheme

@Preview(name = "Light", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_NO)
@Preview(name = "Dark", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "RTL", locale = "ar", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Large text", fontScale = 1.5f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun OrgListItemPreview() {
    MyApplicationTheme {
        Column(
            modifier = Modifier
                .background(MaterialTheme.colorScheme.background)
                .padding(Dimensions.contentPaddingHorizontal),
            verticalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
        ) {
            OrgListItem(
                name = "Demo News",
                description = "An investigative desk covering public procurement and municipal contracts.",
                logoUrl = null,
                verified = true,
                active = true,
                onClick = {},
                responseTimeHint = "Usually replies within 2 working days",
            )

            // A long unverified name with no hint, to check the badge row's wrapping behaviour.
            OrgListItem(
                name = "Građanska mreža za transparentnost i odgovornost",
                description = "Nevladina organizacija koja prati javne nabavke.",
                logoUrl = null,
                verified = false,
                active = true,
                onClick = {},
            )

            OrgListItem(
                name = "Northern Labour Bureau",
                description = "Workplace safety and labour rights reporting.",
                logoUrl = null,
                verified = true,
                active = false,
                onClick = {},
                responseTimeHint = "Usually replies within a week",
            )
        }
    }
}

@Preview(name = "Status chips", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Status chips, large text", fontScale = 1.5f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun WhistleStatusChipPreview() {
    MyApplicationTheme {
        Column(
            modifier = Modifier
                .background(MaterialTheme.colorScheme.background)
                .padding(Dimensions.contentPaddingHorizontal),
            verticalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
        ) {
            WhistleStatusChip(status = ConversationStatus.PENDING)
            WhistleStatusChip(status = ConversationStatus.CLOSED)
            // Renders nothing — an ordinary whistle needs no label.
            WhistleStatusChip(status = ConversationStatus.ACTIVE)
        }
    }
}

@Preview(name = "Banners", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Banners, large text", fontScale = 1.5f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Banners, RTL", locale = "ar", uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun WhistleBannerPreview() {
    MyApplicationTheme {
        Column(
            modifier = Modifier.background(MaterialTheme.colorScheme.background),
            verticalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
        ) {
            WhistleBanner(message = "Waiting for the organisation to accept.")
            WhistleBanner(message = "This whistle is closed.")
            WhistleBanner(
                message = "Showing the last saved list. We could not reach the directory.",
                action = { WhistleBannerAction(label = "Retry", onClick = {}) },
            )
        }
    }
}

@Preview(name = "Filter chips", showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(name = "Filter chips, large text", fontScale = 1.5f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun WhistleFilterChipPreview() {
    MyApplicationTheme {
        Column(
            modifier = Modifier
                .background(MaterialTheme.colorScheme.background)
                .padding(Dimensions.contentPaddingHorizontal),
            verticalArrangement = Arrangement.spacedBy(Dimensions.spacingSmall),
        ) {
            WhistleFilterChip(label = "All", selected = true, onSelectedChange = {})
            WhistleFilterChip(label = "Media", selected = false, onSelectedChange = {})
        }
    }
}
