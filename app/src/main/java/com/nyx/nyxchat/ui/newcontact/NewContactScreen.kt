package com.nyx.nyxchat.ui.newcontact

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.domain.model.ContactFilter
import com.nyx.nyxchat.ui.components.ContactFilterButton
import com.nyx.nyxchat.ui.components.ContactItem
import com.nyx.nyxchat.ui.components.FloatingBottomAction
import com.nyx.nyxchat.ui.components.GlassButton
import com.nyx.nyxchat.ui.icons.NyxIcon
import com.nyx.nyxchat.ui.icons.NyxIcons
import com.nyx.nyxchat.ui.navigation.NavigationHandler
import com.nyx.nyxchat.ui.qrgenerate.QrGenerateSection
import com.nyx.nyxchat.ui.qrscan.QrScanSection
import com.nyx.nyxchat.ui.theme.BricolageGrotesque
import com.nyx.nyxchat.ui.theme.ButtonSize
import com.nyx.nyxchat.ui.theme.NyxTheme
import com.nyx.nyxchat.ui.theme.tracked
import dev.chrisbanes.haze.HazeState

/**
 * New Contact screen.
 * Shows contact selection interface with filter tabs and alphabetically grouped contacts.
 */
@Composable
fun NewContactScreen(
    navigationHandler: NavigationHandler? = null,
    viewModel: NewContactViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val hazeState = remember { HazeState() }

    // The Start button shows only with contacts selected, on the contacts tab
    val showStart = uiState.hasSelectedContacts && uiState.currentFilter == ContactFilter.CONTACTS

    FloatingBottomAction(
        modifier = Modifier.background(NyxTheme.colors.background),
        showButton = showStart,
        button = { buttonModifier ->
            GlassButton(
                text = stringResource(R.string.contact_start_button),
                modifier = buttonModifier,
                onClick = viewModel::onStartChatClicked,
                fillMaxWidth = true,
                size = ButtonSize.Large,
            )
        },
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
        ) {
            // Header section
            HeaderSection(
                onBackClick = { navigationHandler?.navigateUp() },
            )

            if (!uiState.isLoading) {
                // Filter tabs section
                FilterTabsSection(
                    filters = ContactFilter.entries.filter { it != ContactFilter.CONTACTS || uiState.showsContactsTab },
                    currentFilter = uiState.currentFilter,
                    onFilterSelected = viewModel::onFilterSelected,
                )

                // Content section based on selected filter
                when (uiState.currentFilter) {
                    ContactFilter.CONTACTS -> {
                        ContactsListSection(
                            uiState = uiState,
                            bottomClearance = buttonHeight,
                            onContactClick = viewModel::onContactClicked,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    ContactFilter.SCAN_CODE -> {
                        QrScanSection(modifier = Modifier.weight(1f))
                    }
                    ContactFilter.GENERATE_CODE -> {
                        QrGenerateSection(
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Header section with back arrow and title
 */
@Composable
private fun HeaderSection(
    onBackClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Back arrow - 24dp icon
        IconButton(
            onClick = onBackClick,
            modifier = Modifier.size(24.dp),
        ) {
            NyxIcon(
                glyph = NyxIcons.ChevronLeft,
                contentDescription = stringResource(R.string.content_desc_back),
                tint = NyxTheme.colors.content,
                modifier = Modifier.size(24.dp),
            )
        }

        // Title
        Text(
            text = stringResource(R.string.new_contact_title),
            fontSize = 24.sp,
            fontFamily = BricolageGrotesque,
            fontWeight = FontWeight.Normal,
            color = NyxTheme.colors.content,
            letterSpacing = tracked((-1.2).sp),
        )
    }
}

/**
 * Filter tabs section: Contacts, Scan and QR code, without Contacts while there are none
 */
@Composable
private fun FilterTabsSection(
    filters: List<ContactFilter>,
    currentFilter: ContactFilter,
    onFilterSelected: (ContactFilter) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.Center,
    ) {
        // Each tab keeps its third of the width, so two tabs sit centred at the size three have
        Row(
            modifier = Modifier.fillMaxWidth(filters.size / 3f),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            filters.forEach { filter ->
                ContactFilterButton(
                    filter = filter,
                    isSelected = currentFilter == filter,
                    onClick = onFilterSelected,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/**
 * Contacts list section with alphabetical grouping
 */
@Composable
private fun ContactsListSection(
    uiState: NewContactUiState,
    onContactClick: (String) -> Unit,
    bottomClearance: Dp,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.TopCenter,
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 20.dp, top = 20.dp, end = 20.dp, bottom = 20.dp + bottomClearance),
            verticalArrangement = Arrangement.spacedBy(25.dp),
        ) {
            items(
                items = uiState.contactGroups,
                key = { group -> group.letter },
            ) { group ->
                // Letter group section
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    // Letter indicator
                    Text(
                        text = group.letter,
                        fontSize = 14.sp,
                        fontFamily = BricolageGrotesque,
                        fontWeight = FontWeight.Light,
                        color = NyxTheme.colors.contentSecondary,
                        letterSpacing = tracked((-0.7).sp),
                        modifier = Modifier.width(20.dp),
                    )

                    // Contacts in this group
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        group.contacts.forEach { contact ->
                            ContactItem(
                                contact = contact,
                                onClick = { onContactClick(contact.id) },
                            )
                        }
                    }
                }
            }
        }
    }
}
