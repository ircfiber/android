package com.kevinpostal.fiberirc.ui.actions

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.ui.components.AlertRole
import com.kevinpostal.fiberirc.ui.components.LocalAlertRole
import com.kevinpostal.fiberirc.ui.components.Popover
import com.kevinpostal.fiberirc.ui.components.TextButton
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors

/** One row of an [ActionSheet] or a context menu (a `UIAlertAction` / `UIAction`). */
internal data class SheetAction(
    val title: String,
    val destructive: Boolean = false,
    val enabled: Boolean = true,
    val icon: ImageVector? = null,
    val onClick: () -> Unit,
)

/**
 * `UIAlertController`'s action sheet: a [Popover] by the press that opened it, with a centred title over one grey
 * capsule per action. A tap outside or Back cancels. Tapping a button runs its action, then [onDismiss] (so an action
 * that moves its host on to a follow-up step can tell the two apart).
 */
@Composable
internal fun ActionSheet(title: String?, subtitle: String?, actions: List<SheetAction>, onDismiss: () -> Unit) {
    val c = LocalFiberIrcColors.current
    Popover(onDismiss) {
        val heading = listOfNotNull(title, subtitle).joinToString("\n")
        if (heading.isNotEmpty()) {
            Text(
                heading,
                color = c.heading,
                style = MaterialTheme.typography.bodyLarge,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 10.dp).semantics { heading() },
            )
        }
        CompositionLocalProvider(LocalAlertRole provides AlertRole.PLAIN) {
            for (a in actions) {
                TextButton(
                    onClick = {
                        a.onClick()
                        onDismiss()
                    },
                    enabled = a.enabled,
                    destructive = a.destructive,
                ) { Text(a.title) }
            }
        }
    }
}
