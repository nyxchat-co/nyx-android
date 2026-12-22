package com.nyx.nyxchat.ui.paywall

import com.nyx.nyxchat.domain.pay.PaywallGate
import com.nyx.nyxchat.ui.Destinations

/** Where setup goes when it is done: the subscription step, or Home for an account that wants no offer. */
suspend fun PaywallGate.setupEnd(): String = if (offersAtSetupEnd()) Destinations.SETUP_SUBSCRIPTION else Destinations.HOME
