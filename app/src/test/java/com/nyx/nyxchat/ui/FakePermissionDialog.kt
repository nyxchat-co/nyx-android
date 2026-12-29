package com.nyx.nyxchat.ui

import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.core.app.ActivityOptionsCompat

/** The system's permission question under a composition: records what was [asked] and answers with [answer]; an empty one is a question that was interrupted. */
internal class FakePermissionDialog(private val answer: Map<String, Boolean> = emptyMap()) {
    val asked = mutableListOf<List<String>>()

    private val owner = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
                asked += (input as Array<*>).map { it as String }
                @Suppress("UNCHECKED_CAST")
                dispatchResult(requestCode, answer as O)
            }
        }
    }

    @Composable
    fun Provide(content: @Composable () -> Unit) = CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner, content = content)
}
