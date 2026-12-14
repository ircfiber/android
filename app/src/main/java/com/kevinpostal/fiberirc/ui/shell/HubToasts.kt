package com.kevinpostal.fiberirc.ui.shell

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult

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
}
