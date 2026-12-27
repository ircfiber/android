package com.kevinpostal.fiberirc.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.data.api.*
import androidx.browser.customtabs.CustomTabsClient
import androidx.browser.customtabs.CustomTabsIntent
import kotlinx.coroutines.launch

/** Bind the tab to a browser so the site's verified root App Link cannot loop back to Settings. */
internal fun openWebAccount(context: android.content.Context, api: SiteApi) {
    val browser = CustomTabsClient.getPackageName(context, null)
    if (browser != null) try {
        val tab = CustomTabsIntent.Builder().setShowTitle(true).build()
        tab.intent.setPackage(browser)
        tab.launchUrl(context, android.net.Uri.parse(api.baseUrl.trimEnd('/') + "/?/settings=account"))
        return
    } catch (_: android.content.ActivityNotFoundException) { /* Browser was removed. */ }
    android.widget.Toast.makeText(context, "Open IRC Fiber → Settings → Account in your browser.", android.widget.Toast.LENGTH_LONG).show()
}

internal fun SignInMethod.history(): String {
    val dates = java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM)
    return listOfNotNull(display.takeIf { it.isNotBlank() },
        linkedAt.takeIf { it > 0 }?.let { "Linked ${dates.format(java.util.Date(it))}" },
        lastUsedAt.takeIf { it > 0 }?.let { "Last used ${dates.format(java.util.Date(it))}" }).joinToString(" · ")
}

/** Browser provider proof belongs only to that browser's session. Never transfer cookies or retry in-app on return. */
@Composable
internal fun AccountProof(api: SiteApi, methods: SignInMethods, onCancel: () -> Unit, onConfirmed: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var password by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val provider = methods.methods.firstOrNull { it.provider != "apple" }
    AlertDialog(onDismissRequest = { if (!busy) onCancel() }, title = { Text("Confirm it’s you") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (methods.hasPassword) {
                Text("Enter your account password to continue.")
                OutlinedTextField(password, { password = it }, singleLine = true, enabled = !busy,
                    label = { Text("Current password") }, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
            }
            if (provider != null) {
                Text("For ${provider.label}, sign in to the same account and finish this action in the browser. Browser sign-in doesn’t confirm your app session.")
                TextButton(enabled = !busy, onClick = {
                    onCancel(); openWebAccount(context, api)
                }) { Text("Open Account in browser") }
            } else if (!methods.hasPassword) Text("Sign in again with your linked provider, then retry this action.")
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }, confirmButton = {
        if (methods.hasPassword) TextButton(enabled = !busy && password.isNotEmpty(), onClick = {
            busy = true
            scope.launch {
                val result = api.confirmPassword(password)
                password = ""
                busy = false
                result.fold(onSuccess = { onConfirmed() }, onFailure = { error = it.message ?: "Couldn’t confirm your password." })
            }
        }) { Text("Confirm") }
    }, dismissButton = { TextButton(enabled = !busy, onClick = onCancel) { Text("Cancel") } })
}
