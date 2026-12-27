package com.kevinpostal.fiberirc.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalResources
import com.kevinpostal.fiberirc.R

// Translate only known navigation labels, never user-provided names or message content.
private val labels = mapOf(
    "Settings" to R.string.app_label_settings,
    "Account" to R.string.app_label_account,
    "Login Sessions" to R.string.app_label_login_sessions,
    "This Device" to R.string.app_label_this_device,
    "Encryption" to R.string.app_label_encryption,
    "Display" to R.string.app_label_display,
    "Notifications" to R.string.app_label_notifications,
    "Highlight Words" to R.string.app_label_highlight_words,
    "Blocked Users" to R.string.app_label_blocked_users,
    "Search Settings" to R.string.app_label_search_settings,
    "Language" to R.string.app_label_language,
    "Display language" to R.string.app_label_display_language,
    "Appearance" to R.string.app_label_appearance,
    "Text Size" to R.string.app_label_text_size,
    "Reset text size" to R.string.app_label_reset_text,
    "Undo" to R.string.app_label_undo,
    "Home" to R.string.app_label_home,
    "People" to R.string.app_label_people,
    "Voice" to R.string.app_label_voice,
    "Activity" to R.string.app_label_activity,
)

@Composable
internal fun appLabel(title: String): String = labels[title]?.let { LocalResources.current.getString(it) } ?: title
