package com.kevinpostal.fiberirc.ui.shell

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.kevinpostal.fiberirc.ui.components.NavButton
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors

/** Whether another buffer has unread highlights or unread messages (the menu button's tint). */
enum class MenuState { NONE, UNREAD, HIGHLIGHT }

/**
 * The chat's left navigation button (IRCCloud's "menu" glyph): returns to the channel list. Its tint tells whether
 * another buffer has unread highlights (badge red) or unread messages (accent blue). Ports `MenuButton.swift`; a long
 * press is Android's way to the quick switcher (iOS opens it from the keyboard only).
 */
@Composable
fun MenuButton(state: MenuState, onClick: () -> Unit, modifier: Modifier = Modifier, onLongClick: (() -> Unit)? = null) {
    val c = LocalFiberIrcColors.current
    val value = when (state) {
        MenuState.NONE -> null
        MenuState.UNREAD -> "Unread messages"
        MenuState.HIGHLIGHT -> "Unread highlights"
    }
    NavButton(
        Icons.Rounded.Menu,
        "Channels",
        onClick,
        modifier.testTag("hubBack").semantics { if (value != null) stateDescription = value },
        tint = when (state) {
            MenuState.NONE -> c.textSecondary
            MenuState.UNREAD -> c.accent
            MenuState.HIGHLIGHT -> c.badge
        },
        onLongClick = onLongClick,
        onLongClickLabel = "Jump to channel",
    )
}
