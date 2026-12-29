/* SPDX-License-Identifier: GPL-3.0-only */
package app.revera.desktop.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf

internal class DesktopTextInputFocusTracker {
    private val focusedTokens = HashSet<Any>()

    val isAnyFocused: Boolean
        get() = synchronized(focusedTokens) { focusedTokens.isNotEmpty() }

    fun setFocused(token: Any, focused: Boolean) {
        synchronized(focusedTokens) {
            if (focused) {
                focusedTokens.add(token)
            } else {
                focusedTokens.remove(token)
            }
        }
    }
}

val LocalDesktopTextInputFocus = staticCompositionLocalOf<((token: Any, focused: Boolean) -> Unit)?> { null }

@Composable
fun rememberDesktopTextInputFocusCallback(
    onFocusChange: (Boolean) -> Unit = {},
): (Boolean) -> Unit {
    val reporter = LocalDesktopTextInputFocus.current
    val token = remember { Any() }
    val latestOnFocusChange by rememberUpdatedState(onFocusChange)
    DisposableEffect(token, reporter) {
        onDispose { reporter?.invoke(token, false) }
    }
    return remember(token, reporter) {
        { focused ->
            reporter?.invoke(token, focused)
            latestOnFocusChange(focused)
        }
    }
}
