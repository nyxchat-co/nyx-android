package com.nyx.nyxchat.ui.qrscan

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModelStoreOwner

/**
 * The one [QrScanViewModel] of the app, kept by the activity: the scan tab and the app-level
 * invite host drive and read the same connect flow, so a link and a camera code never run two of
 * them side by side and only the host reacts to the flow's modals.
 */
@Composable
fun rememberScanFlowViewModel(): QrScanViewModel = hiltViewModel(viewModelStoreOwner = checkNotNull(LocalActivity.current as? ViewModelStoreOwner))
