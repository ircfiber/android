package com.kevinpostal.fiberirc.ui.media

import androidx.compose.runtime.Composable
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/**
 * A full-bleed modal over whatever shows it (a UIKit `.fullScreenCover`): its own back handling via [onDismiss].
 * The image viewer presents itself in this; sheets use a PageSheet. Composition locals (theme, colours) carry through.
 */
@Composable
internal fun FullScreenDialog(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        content = content,
    )
}
