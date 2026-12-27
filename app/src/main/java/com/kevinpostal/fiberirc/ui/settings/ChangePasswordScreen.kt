package com.kevinpostal.fiberirc.ui.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import com.kevinpostal.fiberirc.ui.components.AlertDialog
import com.kevinpostal.fiberirc.ui.components.AlertMessage
import com.kevinpostal.fiberirc.ui.components.NavTextButton
import com.kevinpostal.fiberirc.ui.components.OutlinedTextField
import com.kevinpostal.fiberirc.ui.components.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.kevinpostal.fiberirc.data.api.SiteApi
import com.kevinpostal.fiberirc.data.api.changePassword
import com.kevinpostal.fiberirc.data.api.signInMethods
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import com.kevinpostal.fiberirc.data.irc.LinkOpener
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlinx.coroutines.launch

/** The client-side checks and wording of the web client (SettingsAccount.svelte); null when the input may be sent. */
internal fun changePasswordProblem(old: String, new: String, again: String, first: Boolean = false): String? = when {
    (!first && old.isEmpty()) || new.isEmpty() -> "Please fill in all fields"
    new != again -> "New passwords do not match"
    new.length < 8 -> "Password must be at least 8 characters"
    else -> null
}

/**
 * Settings → Account → Change Password (ports `ChangePasswordViewController`): POST /api/me/password; the server
 * signs every other session out. First passwords require fresh proof, not a current password.
 */
@Composable
fun ChangePasswordScreen(api: SiteApi, baseUrl: String, openLinksInApp: Boolean, onBack: () -> Unit) {
    val c = LocalFiberIrcColors.current
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    var current by remember { mutableStateOf("") }
    var new by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var ended by remember { mutableStateOf<Int?>(null) }
    val first = remember { FocusRequester() }
    var methods by remember { mutableStateOf<com.kevinpostal.fiberirc.data.api.SignInMethods?>(null) }
    val hasPassword = methods?.hasPassword
    var proof by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        api.signInMethods().fold(onSuccess = { methods = it }, onFailure = { errorText = it.message })
    }
    LaunchedEffect(hasPassword) { if (hasPassword != null) first.requestFocus() }

    fun save() {
        if (saving || hasPassword == null) return
        changePasswordProblem(current, new, confirm, first = hasPassword == false)?.let { errorText = it; return }
        saving = true
        scope.launch {
            val result = if (hasPassword == true) api.changePassword(current, new)
                else api.postJson("api/me/password", buildJsonObject { put("newPassword", new) }).map { 0 }
            result.fold(
                onSuccess = {
                    errorText = null
                    focus.clearFocus()
                    current = ""; new = ""; confirm = ""
                    ended = it
                },
                onFailure = {
                    if (it == com.kevinpostal.fiberirc.data.api.SiteApiError.ReauthRequired) proof = true else errorText = it.message
                },
            )
            saving = false
        }
    }

    @Composable
    fun field(value: String, placeholder: String, last: Boolean, modifier: Modifier = Modifier, onChange: (String) -> Unit) {
        OutlinedTextField(
            value = value,
            onValueChange = onChange,
            placeholder = { Text(placeholder) },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                autoCorrectEnabled = false,
                keyboardType = KeyboardType.Password,
                imeAction = if (last) ImeAction.Done else ImeAction.Next,
            ),
            keyboardActions = KeyboardActions(onDone = { save() }),
            modifier = modifier.fillMaxWidth(),
        )
    }

    SettingsScaffold(
        title = if (hasPassword == false) "Set a password" else "Change Password",
        onBack = onBack,
        actions = { NavTextButton(if (hasPassword == false) "Set password" else "Save", ::save, prominent = true, enabled = !saving && hasPassword != null) },
    ) {
        settingsSection(
            key = "fields",
            footer = errorText,
            footerColor = c.error,
            rows = listOf(
                { if (hasPassword == true) field(current, "Current Password", last = false, Modifier.focusRequester(first)) { current = it } },
                { field(new, "New Password", last = false, if (hasPassword == false) Modifier.focusRequester(first) else Modifier) { new = it } },
                { field(confirm, "Confirm New Password", last = true) { confirm = it } },
            ),
        )
        settingsSection(
            key = "forgot",
            footer = if (hasPassword == false) "Setting a first password requires a recent sign-in and keeps your other sessions open." else "Changing your password signs out other sessions.",
            rows = listOf {
                SettingsRow(
                    "Forgot Password…",
                    titleColor = c.link,
                    onClick = { LinkOpener.open(context, "${baseUrl.trimEnd('/')}/forgot", openLinksInApp) },
                )
            },
        )
    }

    if (proof) methods?.let { AccountProof(api, it, onCancel = { proof = false }, onConfirmed = { proof = false; save() }) }
    ended?.let { n ->
        AlertDialog(
            onDismissRequest = { ended = null; onBack() },
            title = { Text("Password Changed") },
            text = if (n > 0) ({ AlertMessage("Signed out of $n other sessions.") }) else null,
            confirmButton = { TextButton(onClick = { ended = null; onBack() }) { Text("OK") } },
        )
    }
}
