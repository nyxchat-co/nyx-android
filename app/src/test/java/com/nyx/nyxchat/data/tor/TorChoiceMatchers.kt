package com.nyx.nyxchat.data.tor

import org.mockito.kotlin.argThat

/** Matches the choice reader a caller hands to [TorController.start] by what it reads, since two readers are never equal. */
fun yields(choice: TorBridgeChoice): () -> TorBridgeChoice = argThat { invoke() == choice }
