package com.kevinpostal.fiberirc.ui.shell

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * One bottom-center pill above the tab bar and voice dock (ports iOS `HubToast`): one message at a
 * time, an optional action button ("Undo"), VoiceOver announcement via the Snackbar semantics.
 * Owned by [HubScaffold]; call layers emit into [show] through `CallCenter.toasts` and the People
 * mutations (Phase 5).
 */
class HubToasts(val host: SnackbarHostState = SnackbarHostState()) {
    suspend fun show(
        text: String,
        actionLabel: String? = null,
        duration: SnackbarDuration = SnackbarDuration.Short,
    ): SnackbarResult =
        host.showSnackbar(text, actionLabel, withDismissAction = actionLabel == null, duration = duration)

    fun dismiss() {
        host.currentSnackbarData?.dismiss()
    }

    /**
     * An Undo toast (remove friend, ignore): [SnackbarDuration.Indefinite] with a 5 s auto-dismiss,
     * the iOS pill's hold. Runs [onUndo] when Undo is tapped.
     */
    fun showUndo(scope: CoroutineScope, text: String, actionLabel: String, onUndo: suspend () -> Unit) {
        scope.launch {
            val auto = launch {
                delay(UNDO_MILLIS)
                host.currentSnackbarData?.dismiss()
            }
            val result = show(text, actionLabel, SnackbarDuration.Indefinite)
            auto.cancel()
            if (result == SnackbarResult.ActionPerformed) onUndo()
        }
    }

    companion object {
        const val UNDO_MILLIS = 5_000L
    }
}
