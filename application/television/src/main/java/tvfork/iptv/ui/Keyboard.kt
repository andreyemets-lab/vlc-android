// SPDX-License-Identifier: GPL-2.0-or-later
package tvfork.iptv.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import android.view.View
import android.view.inputmethod.InputMethodManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalView
import androidx.core.content.getSystemService
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

private const val HIDING_TIMEOUT = 1000L

/**
 * Leaves a text field: the keyboard is hidden first, then the action which moves the focus is called.
 *
 * If the focus leaves the text field while the keyboard is shown, the one of Android TV 11 opens another hidden one, which
 * keeps the arrows of the remote for itself. Nothing can be selected anymore, even in the other applications.
 */
@Composable
internal fun rememberFieldExit(): (() -> Unit) -> Unit {
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    return remember(view, scope) {
        { moveFocus ->
            scope.launch {
                view.hideKeyboard()
                moveFocus()
            }
        }
    }
}

private suspend fun View.hideKeyboard() {
    val manager = context.getSystemService<InputMethodManager>() ?: return
    withTimeoutOrNull(HIDING_TIMEOUT) {
        suspendCancellableCoroutine { continuation ->
            val receiver = object : ResultReceiver(Handler(Looper.getMainLooper())) {
                override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                    if (continuation.isActive) continuation.resume(Unit)
                }
            }
            // False when there is nothing to hide: the receiver isn't called then
            if (!manager.hideSoftInputFromWindow(windowToken, 0, receiver) && continuation.isActive) continuation.resume(Unit)
        }
    }
}
