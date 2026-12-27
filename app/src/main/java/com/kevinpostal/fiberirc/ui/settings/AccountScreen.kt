package com.kevinpostal.fiberirc.ui.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import com.kevinpostal.fiberirc.ui.components.DropdownMenu
import com.kevinpostal.fiberirc.ui.components.DropdownMenuItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.kevinpostal.fiberirc.data.api.IrcAccount
import com.kevinpostal.fiberirc.data.api.IrcAccountStatus
import com.kevinpostal.fiberirc.data.api.Me
import com.kevinpostal.fiberirc.data.api.SessionBootstrap
import com.kevinpostal.fiberirc.data.api.SiteApi
import com.kevinpostal.fiberirc.data.api.SignInMethods
import com.kevinpostal.fiberirc.data.api.AuthProvider
import com.kevinpostal.fiberirc.data.api.SignInMethod
import com.kevinpostal.fiberirc.data.api.SiteApiError
import com.kevinpostal.fiberirc.data.api.signInMethods
import com.kevinpostal.fiberirc.ui.shell.SessionActions
import com.kevinpostal.fiberirc.data.api.decodeAs
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

private enum class IrcRow { ACCOUNT, PASSWORD, SERVER, STATUS, RETRY }

/**
 * Settings → Account (ports `AccountSettingsViewController`): username and email, Change Password, and the
 * NickServ account this account owns on the IRC Fiber network (credentials for other IRC clients; retry when
 * registration failed). Calls GET /api/me, GET /api/me/irc-account, POST /api/me/irc-account/retry.
 */
@Composable
fun AccountScreen(api: SiteApi, actions: SessionActions, onChangePassword: () -> Unit, onSessions: () -> Unit, onBack: () -> Unit) {
    val c = LocalFiberIrcColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var me by remember { mutableStateOf<Me?>(null) }
    var irc by remember { mutableStateOf<IrcAccount?>(null) }
    var ircError by remember { mutableStateOf<Throwable?>(null) }
    var showsPassword by remember { mutableStateOf(false) }
    var retrying by remember { mutableStateOf(false) }
    var passwordMenu by remember { mutableStateOf(false) }
    var methods by remember { mutableStateOf<SignInMethods?>(null) }
    var providers by remember { mutableStateOf<List<AuthProvider>>(emptyList()) }
    var pending by remember { mutableStateOf<SignInMethod?>(null) }
    var updating by remember { mutableStateOf(false) }
    var refresh by remember { mutableStateOf(0) }
    var editingProfile by remember { mutableStateOf(false) }
    var avatar by remember { mutableStateOf(false) }
    if (avatar) AvatarSettings(api) { avatar = false }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var confirmation by remember { mutableStateOf<Confirmation?>(null) }
    val alerts = rememberAlertState()

    fun unlink(method: SignInMethod) {
        if (updating) return
        updating = true
        scope.launch {
            api.deletePath(listOf("api", "me", "sign-in-methods", method.ref)).fold(onSuccess = {
                methods = methods?.let { old -> old.copy(methods = old.methods.filterNot { it.ref == method.ref }) }
                refresh++
            }, onFailure = { if (it == SiteApiError.ReauthRequired) pending = method else alerts.show("Method not unlinked", it) })
            updating = false
        }
    }
    pending?.let { method -> methods?.let { linked ->
        AccountProof(api, linked, onCancel = { pending = null }, onConfirmed = { pending = null; unlink(method) })
    } }
    LaunchedEffect(refresh) {
        coroutineScope {
            val available = async { api.authProviders() }
            val account = async { api.me() }
            val nickserv = async { api.ircAccount().decodeAs(IrcAccount.serializer()) }
            val linked = async { api.signInMethods() }
            account.await().onSuccess { me = it }.onFailure { alerts.show("Couldn’t load account", it) }
            linked.await().onSuccess { methods = it }.onFailure { alerts.show("Couldn’t load sign-in methods", it) }
            available.await().onSuccess { providers = it }.onFailure { alerts.show("Couldn’t load providers", it) }
            nickserv.await().fold(onSuccess = { irc = it; ircError = null }, onFailure = { ircError = it })
        }
    }

    val ircRows = when (irc?.status) {
        IrcAccountStatus.READY -> listOf(IrcRow.ACCOUNT, IrcRow.PASSWORD, IrcRow.SERVER)
        IrcAccountStatus.PENDING, IrcAccountStatus.UNAVAILABLE -> listOf(IrcRow.STATUS, IrcRow.RETRY)
        IrcAccountStatus.NONE, null -> emptyList()
    }
    val ircFooter = when {
        ircError != null && irc == null -> ircError?.message
        irc?.status == IrcAccountStatus.READY -> "Registered with NickServ on ${irc?.network ?: "IRC Fiber"}."
        irc?.status == IrcAccountStatus.UNAVAILABLE -> irc?.reason
        irc?.status == IrcAccountStatus.NONE -> "This account has no IRC Fiber network."
        else -> null
    }

    fun retry() {
        if (retrying) return
        retrying = true
        scope.launch {
            api.retryIrcAccount()
            SessionBootstrap.ircAccountWaitingForReady(api, attempts = 12, intervalMs = 1_000)
                .fold(onSuccess = { irc = it; ircError = null }, onFailure = { ircError = it })
            retrying = false
        }
    }

    val allowance = historyAllowance(me?.historyPlan)
    val profileTitle = appLabel("Profile")
    val methodsTitle = appLabel("Sign-in methods")
    val dangerTitle = appLabel("Danger zone")
    SettingsScaffold(title = appLabel("Account"), onBack = onBack) {
        settingsSection(
            key = "profile",
            header = profileTitle,
            rows = listOf(
                { SettingsRow(appLabel("Username"), value = me?.username ?: "…", onClick = if (me != null) ({ renaming = true }) else null, trailing = { Chevron() }) },
                { SettingsRow("Edit profile", onClick = if (me != null) ({ editingProfile = true }) else null, trailing = { Chevron() }) },
                { SettingsRow(appLabel("Profile picture"), subtitle = "Change avatar or reuse a saved picture", onClick = { avatar = true }, trailing = { Chevron() }) },
                { SettingsRow(appLabel("Email"), value = me?.let { m -> m.email.ifEmpty { "None" } } ?: "…") },
            ),
        )
        if (allowance != null && me != null) settingsSection(key = "allowance", rows = listOf({
            SettingsRow("Chat history allowance", subtitle = allowance)
        }))
        settingsSection(key = "password", header = methodsTitle, rows = listOf<@Composable () -> Unit>(
            { SettingsRow(if (methods?.hasPassword == false) "Set a password" else "Change Password", onClick = onChangePassword, trailing = { Chevron() }) },
            { SettingsRow("Review sessions", onClick = onSessions, trailing = { Chevron() }) },
        ) + methods?.methods.orEmpty().map { method ->
            @Composable {
                val canRemove = methods?.hasPassword == true || (methods?.methods?.size ?: 0) > 1
                SettingsRow(method.label, subtitle = method.history(), value = if (canRemove) "Unlink" else "Only sign-in method",
                    onClick = if (!canRemove || updating) null else ({
                        confirmation = Confirmation("Unlink ${method.label}?", "${method.display} will no longer sign you in.", "Unlink") { unlink(method) }
                    }))
            }
        } + providers.filter { provider -> methods?.methods?.none { it.provider == provider.name } == true && provider.name != "apple" }.map { provider ->
            @Composable {
                SettingsRow(provider.label, subtitle = "Not linked", value = "Link", onClick = {
                    confirmation = Confirmation("Link ${provider.label}?", "In the browser, check that you’re signed in as ${me?.username.orEmpty()}, then choose Link next to ${provider.label}. Return here and refresh sign-in methods.", "Open Account") {
                        openWebAccount(context, api)
                    }
                })
            }
        })
        item { SettingsRow("Refresh sign-in methods", onClick = if (updating) null else ({ refresh++ })) }
        settingsSection(key = "delete", header = dangerTitle, rows = listOf({
            SettingsRow("Delete Account…", titleColor = c.error, onClick = if (deleting) null else ({
                confirmation = deleteConfirmation {
                    deleting = true
                    scope.launch {
                        actions.deleteAccount().onFailure { alerts.show("Account not deleted", it) }
                        deleting = false
                    }
                }
            }))
        }))
        settingsSection(
            key = "irc",
            header = "IRC Account",
            footer = ircFooter,
            rows = ircRows.map { row ->
                {
                    val a = irc
                    when (row) {
                        IrcRow.ACCOUNT -> SettingsRow("Account", value = a?.account)
                        IrcRow.PASSWORD -> Box {
                            SettingsRow(
                                "NickServ Password",
                                value = if (showsPassword) a?.password else "••••••••",
                                onClick = { if (!a?.password.isNullOrEmpty()) passwordMenu = true },
                            )
                            DropdownMenu(expanded = passwordMenu, onDismissRequest = { passwordMenu = false }) {
                                DropdownMenuItem(
                                    text = { Text(if (showsPassword) "Hide Password" else "Show Password") },
                                    onClick = { passwordMenu = false; showsPassword = !showsPassword },
                                )
                                DropdownMenuItem(
                                    text = { Text("Copy Password") },
                                    onClick = {
                                        passwordMenu = false
                                        a?.password?.let { copySensitive(context, "NickServ Password", it) }
                                    },
                                )
                            }
                        }
                        IrcRow.SERVER -> SettingsRow("Server", value = "${a?.host ?: ""}:${a?.port?.toString() ?: ""}")
                        IrcRow.STATUS -> SettingsRow(
                            "Status",
                            value = if (a?.status == IrcAccountStatus.PENDING) "Registering…" else "Not registered",
                        )
                        IrcRow.RETRY -> SettingsRow(
                            if (retrying) "Retrying…" else "Retry Registration",
                            titleColor = if (retrying) c.textSecondary else c.link,
                            onClick = if (retrying) null else ::retry,
                        )
                    }
                }
            },
        )
    }
    me?.let { account ->
        if (editingProfile) EditProfile(api, account, { editingProfile = false }) {
            me = it; editingProfile = false; alerts.show("Profile saved", "Your profile has been updated.")
        }
        if (renaming) RenameAccount(api, account, { renaming = false }) { updated, notice ->
            actions.usernameChosen(updated.id)
            me = updated; renaming = false; alerts.show("Username", notice)
        }
    }
    ConfirmDialog(confirmation) { confirmation = null }
    ErrorDialog(alerts)
}
