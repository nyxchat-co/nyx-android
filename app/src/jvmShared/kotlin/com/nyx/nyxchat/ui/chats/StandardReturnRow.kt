package com.nyx.nyxchat.ui.chats

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nyx.nyxchat.R
import com.nyx.nyxchat.ui.theme.Dimensions
import com.nyx.nyxchat.ui.whistles.components.WhistleBanner

/** The way back from Standard above the chat list, while there is one to offer. */
@Composable
fun StandardReturnRow(viewModel: StandardReturnViewModel = hiltViewModel()) {
    val showing by viewModel.showing.collectAsStateWithLifecycle()
    showing?.let {
        StandardReturnBanner(onClick = viewModel::onGoBack)
        LaunchedEffect(it) { viewModel.onDrawn() }
    }
}

/** One quiet line, the whole of it the button. */
@Composable
internal fun StandardReturnBanner(onClick: () -> Unit, modifier: Modifier = Modifier) {
    WhistleBanner(
        message = stringResource(R.string.tor_offer_return_row),
        modifier = modifier
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = Dimensions.minTouchTarget),
    )
}
