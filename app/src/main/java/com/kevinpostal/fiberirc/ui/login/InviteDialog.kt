package com.kevinpostal.fiberirc.ui.login

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.ui.shell.AppRouter

@Composable
internal fun InviteDialog(login: LoginViewModel, state: LoginUiState) {
    val pending by AppRouter.pendingAccount.collectAsState()
    val action = pending?.takeIf { it.path == "/invite" } ?: return
    if (!state.formVisible || state.guidelinesVisible || state.mode != LoginMode.SIGN_IN) return
    var nick by remember(action) { mutableStateOf<String?>(null) }
    var error by remember(action) { mutableStateOf<String?>(null) }
    var email by remember(action) { mutableStateOf("") }
    var password by remember(action) { mutableStateOf("") }
    var refresh by remember(action) { mutableIntStateOf(0) }
    LaunchedEffect(action, refresh) {
        error = null
        login.api.invitedNick(action.token).fold(onSuccess = { nick = it }, onFailure = { error = it.message })
    }
    fun close() { if (!state.busy) AppRouter.pendingAccount.compareAndSet(action, null) }
    AlertDialog(onDismissRequest = ::close, title = { Text("Finish your invite") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            nick?.let {
                Text("This invite is locked to nick $it.")
                OutlinedTextField(email, { email = it }, singleLine = true, enabled = !state.busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), label = { Text("Email") })
                OutlinedTextField(password, { password = it }, singleLine = true, enabled = !state.busy,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), visualTransformation = PasswordVisualTransformation(), label = { Text("Password · at least 8 characters") })
            }
            if (nick == null && error == null) Text("Checking invitation…")
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (state.statusIsError && state.status.isNotBlank()) Text(state.status, color = MaterialTheme.colorScheme.error)
        }
    }, confirmButton = {
        if (nick == null && error != null) TextButton(onClick = { refresh++ }) { Text("Retry") }
        if (nick != null) Button(enabled = !state.busy, onClick = {
            error = when {
                !android.util.Patterns.EMAIL_ADDRESS.matcher(email.trim()).matches() -> "Enter a valid email address."
                password.trim().length < 8 -> "Password must be at least 8 characters."
                password.trim() != password -> "Invite passwords can’t start or end with spaces."
                else -> null
            }
            if (error == null) { login.acceptInvite(action, email.trim(), password); password = "" }
        }) { Text(if (state.busy) "Creating…" else "Create account") }
    }, dismissButton = { TextButton(enabled = !state.busy, onClick = ::close) { Text("Cancel") } })
}
