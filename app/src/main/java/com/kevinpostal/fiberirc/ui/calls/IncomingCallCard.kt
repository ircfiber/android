package com.kevinpostal.fiberirc.ui.calls

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.R
import com.kevinpostal.fiberirc.data.calls.CallView
import com.kevinpostal.fiberirc.ui.chat.LetterAvatar
import com.kevinpostal.fiberirc.ui.components.Button
import com.kevinpostal.fiberirc.ui.components.TextButton
import com.kevinpostal.fiberirc.ui.components.glass
import com.kevinpostal.fiberirc.ui.theme.Corners
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors

/**
 * The foreground incoming-call card: the caller's avatar, "Incoming call from {name}", "is calling
 * you…", the leave-room warning, a red Decline and a green Answer capsule, and the two quick
 * replies (decline + send that DM on the callee network).
 */
@Composable
fun IncomingCallCard(
    call: CallView,
    currentRoomName: String?,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
    onQuickReply: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalFiberIrcColors.current
    val quickBusy = stringResource(R.string.call_quick_busy)
    val quickLater = stringResource(R.string.call_quick_later)
    Column(
        modifier
            .testTag("incomingCallCard")
            .glass(Corners.card)
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            LetterAvatar(call.nick, 40.dp, shape = CircleShape)
            Spacer(Modifier.width(Grid.margin))
            Column {
                Text(
                    stringResource(R.string.call_incoming_from, call.nick),
                    style = MaterialTheme.typography.titleMedium,
                    color = c.textPrimary,
                )
                Text(
                    stringResource(R.string.call_is_calling),
                    style = MaterialTheme.typography.bodyMedium,
                    color = c.textSecondary,
                )
            }
        }
        if (currentRoomName != null) {
            Spacer(Modifier.height(8.dp))
            Text(
                stringResource(R.string.call_accept_will_leave, currentRoomName),
                style = MaterialTheme.typography.bodySmall,
                color = c.error,
            )
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = onDecline,
                color = c.error,
                modifier = Modifier.weight(1f).testTag("incomingCallDecline"),
            ) {
                Text(stringResource(R.string.call_decline))
            }
            Button(
                onClick = onAccept,
                color = c.online,
                modifier = Modifier.weight(1f).testTag("incomingCallAccept"),
            ) {
                Text(stringResource(R.string.call_accept))
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { onQuickReply(quickBusy) }, modifier = Modifier.weight(1f)) {
                Text(quickBusy, style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = { onQuickReply(quickLater) }, modifier = Modifier.weight(1f)) {
                Text(quickLater, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
