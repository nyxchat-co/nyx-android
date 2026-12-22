@file:OptIn(ExperimentalComposeUiApi::class)

package com.nyx.nyxchat.ui.components

import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest

/**
 * Asks the keyboard to keep whatever is typed into [content]'s text fields out of its
 * personalised dictionary, suggestions history and typing model.
 *
 * Every input session a text field inside [content] starts carries
 * [EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING] on its [EditorInfo], the same flag Gboard's
 * incognito mode uses. It is a request to the keyboard: Gboard honours it, and a keyboard that
 * ignores it can still learn the text. Keep `KeyboardOptions(autoCorrectEnabled = false)` on the
 * field alongside it; that is a separate, weaker hint and the two cover different keyboards.
 *
 * Wrap the layout that holds the field. The field keeps its parent-scope modifiers (such as
 * `Modifier.weight`) that way, because [content] is a plain composable lambda with no layout scope.
 *
 * @param enabled when false, input sessions pass through untouched. Callers that need the flag for
 *   one conversation type only pass the condition here and keep the same composition structure in
 *   both cases, so the field keeps its state. Changing it swaps the interceptor, which restarts an
 *   open input session once so the keyboard picks up the new flags.
 */
@Composable
fun NoPersonalizedLearning(
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    InterceptPlatformTextInput(
        interceptor = noPersonalizedLearningInterceptor(enabled),
        content = content,
    )
}

/**
 * The interceptor [NoPersonalizedLearning] installs for [enabled].
 *
 * Compose restarts the input session whenever it is handed a different interceptor instance, and a
 * composer can recompose the wrapper on every keystroke. Both interceptors are therefore top-level
 * singletons rather than lambdas built during composition: the same `enabled` always yields the
 * same instance whatever recomposes around it, so the session survives typing, and only a change of
 * `enabled` swaps it. `NoPersonalizedLearningTest` pins both halves against a real text field.
 */
internal fun noPersonalizedLearningInterceptor(enabled: Boolean): PlatformTextInputInterceptor = if (enabled) NoPersonalizedLearningInterceptor else PassThroughInterceptor

private val NoPersonalizedLearningInterceptor = PlatformTextInputInterceptor { request, nextHandler ->
    nextHandler.startInputMethod(request.withNoPersonalizedLearning())
}

private val PassThroughInterceptor = PlatformTextInputInterceptor { request, nextHandler ->
    nextHandler.startInputMethod(request)
}

/**
 * Wraps this request so the [EditorInfo] it fills in also carries
 * [EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING].
 *
 * The flag is ORed in after the original request has written `outAttributes`, because the original
 * assigns `imeOptions` outright and would replace a flag set earlier. Every other bit, and the
 * [InputConnection] the original returns, stay exactly as the original produced them. Delegating
 * with `by original` forwards any member a later Compose release adds to the interface.
 */
internal fun PlatformTextInputMethodRequest.withNoPersonalizedLearning(): PlatformTextInputMethodRequest {
    val original = this
    return object : PlatformTextInputMethodRequest by original {
        override fun createInputConnection(outAttributes: EditorInfo): InputConnection {
            val connection = original.createInputConnection(outAttributes)
            outAttributes.imeOptions =
                outAttributes.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            return connection
        }
    }
}
