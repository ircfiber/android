package com.kevinpostal.fiberirc.ui.login

import android.content.ActivityNotFoundException
import android.content.Context
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kevinpostal.fiberirc.R
import com.kevinpostal.fiberirc.data.SessionStart
import com.kevinpostal.fiberirc.ui.components.AlertDialog
import com.kevinpostal.fiberirc.ui.components.AlertMessage
import com.kevinpostal.fiberirc.ui.components.Button
import com.kevinpostal.fiberirc.ui.components.CircularProgressIndicator
import com.kevinpostal.fiberirc.ui.components.NavBar
import com.kevinpostal.fiberirc.ui.components.FieldCaption
import com.kevinpostal.fiberirc.ui.components.OutlinedTextField
import com.kevinpostal.fiberirc.ui.components.TextButton
import com.kevinpostal.fiberirc.ui.theme.Corners
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors

/**
 * First screen (ports `LoginViewController` + `SignupViewController`): sign in with the ircfiber.com account,
 * create one natively ([LoginMode.SIGN_UP]), then wait for its emailed confirmation ([LoginMode.CHECK_EMAIL]).
 * Only the status row shows while a stored session is probed. [onSession] receives the connections to start once
 * signed in.
 *
 * Signup verification polling follows this screen's lifecycle: [LoginViewModel.setSignupForeground] is true only
 * while the screen is RESUMED and false once it pauses or leaves composition.
 */
@Composable
fun LoginScreen(
    viewModel: LoginViewModel,
    baseUrl: String,
    onSession: (SessionStart) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    InviteDialog(viewModel, state)
    val session by viewModel.session.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    var moreOpen by remember { mutableStateOf(false) }
    var fund by remember { mutableStateOf(false) }
    if (fund) com.kevinpostal.fiberirc.ui.shell.FundDialog(viewModel.api, signedIn = false) { fund = false }
    val c = LocalFiberIrcColors.current

    LaunchedEffect(session) {
        session?.let {
            viewModel.sessionShown()
            onSession(it)
        }
    }

    LifecycleResumeEffect(viewModel) {
        viewModel.setSignupForeground(true)
        onPauseOrDispose { viewModel.setSignupForeground(false) }
    }

    // Back from creating an account or waiting for its email returns to sign-in (the same local exit as the
    // buttons); while the registration POST or the sign-in hand-off runs, Back is swallowed instead.
    BackHandler(state.mode != LoginMode.SIGN_IN) {
        if (!state.busy) {
            focus.clearFocus()
            viewModel.showSignIn()
        }
    }

    fun open(url: String?) {
        url ?: return
        focus.clearFocus()
        if (!openCustomTab(context, url)) viewModel.showError("No browser available to sign in")
    }

    fun openPage(path: String) {
        focus.clearFocus()
        if (!openCustomTab(context, "${baseUrl.trimEnd('/')}/$path")) viewModel.showError("No browser available")
    }

    val enabled = !state.busy
    val scroll = key(state.mode) { rememberScrollState() }
    val status = remember { BringIntoViewRequester() }
    LaunchedEffect(state.status, state.statusIsError) {
        if (state.statusIsError) status.bringIntoView()
    }
    Column(Modifier.fillMaxSize().background(c.navBar).safeDrawingPadding().imePadding()) {
        NavBar(title = "IRC Fiber", titleContent = { Wordmark(17) })
        // The site auth card: panel surface, 8pt corners, hairline border (LoginViewController's card).
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(c.background)
                .verticalScroll(scroll)
                .padding(horizontal = Grid.margin, vertical = Grid.section),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(c.panel)
                    .border(1.dp, c.border, RoundedCornerShape(8.dp))
                    .padding(horizontal = Grid.margin, vertical = Grid.section),
                verticalArrangement = Arrangement.spacedBy(Grid.margin),
            ) {
                LoginHeader(
                    title = when (state.mode) {
                        LoginMode.SIGN_IN -> "Sign in with your ircfiber.com account"
                        LoginMode.SIGN_UP -> null
                        LoginMode.CHECK_EMAIL -> null
                    },
                    heading = when (state.mode) {
                        LoginMode.SIGN_IN -> null
                        LoginMode.SIGN_UP -> "Create account"
                        LoginMode.CHECK_EMAIL -> "Check your email"
                    },
                )

                if (state.formVisible) {
                    when (state.mode) {
                        LoginMode.SIGN_IN -> {
                            FieldCaption("Username")
                            OutlinedTextField(
                                value = state.username,
                                onValueChange = viewModel::setUsername,
                                placeholder = { Text("nick") },
                                singleLine = true,
                                enabled = enabled,
                                keyboardOptions = KeyboardOptions(
                                    capitalization = KeyboardCapitalization.None,
                                    autoCorrectEnabled = false,
                                    keyboardType = KeyboardType.Ascii,
                                    imeAction = ImeAction.Next,
                                ),
                                modifier = Modifier.fillMaxWidth().testTag("Username"),
                            )
                            FieldCaption("Password")
                            OutlinedTextField(
                                value = state.password,
                                onValueChange = viewModel::setPassword,
                                singleLine = true,
                                enabled = enabled,
                                visualTransformation = PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(
                                    autoCorrectEnabled = false,
                                    keyboardType = KeyboardType.Password,
                                    imeAction = ImeAction.Go,
                                ),
                                keyboardActions = KeyboardActions(onGo = {
                                    focus.clearFocus()
                                    viewModel.signIn()
                                }),
                                modifier = Modifier.fillMaxWidth().testTag("Password"),
                            )
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                TextButton(onClick = { openPage("forgot") }, enabled = enabled) {
                                    Text("Forgot password?")
                                }
                            }
                            Button(
                                onClick = {
                                    focus.clearFocus()
                                    viewModel.signIn()
                                },
                                enabled = enabled,
                                color = c.submitGreen,
                                shape = Corners.field,
                                modifier = Modifier.fillMaxWidth().heightIn(min = Grid.tapTarget).testTag("signInButton"),
                            ) { Text("Sign in") }
                            if ("google" in state.enabledProviders) {
                                Button(
                                    onClick = { open(viewModel.providerSignInUrl("google")) },
                                    enabled = enabled,
                                    color = Color.White,
                                    shape = Corners.field,
                                    modifier = Modifier.fillMaxWidth().border(1.dp, c.border, Corners.field).testTag("googleSignInButton"),
                                ) {
                                    Icon(painterResource(R.drawable.google_g), null, Modifier.padding(end = Grid.gutter), tint = Color.Unspecified)
                                    Text("Continue with Google")
                                }
                            }
                            if ("github" in state.enabledProviders) {
                                Button(
                                    onClick = { open(viewModel.providerSignInUrl("github")) },
                                    enabled = enabled,
                                    color = Color(0xFF24292F),
                                    shape = Corners.field,
                                    modifier = Modifier.fillMaxWidth().border(1.dp, c.border, Corners.field).testTag("githubSignInButton"),
                                ) {
                                    Icon(painterResource(R.drawable.github_mark), null, Modifier.padding(end = Grid.gutter))
                                    Text("Continue with GitHub")
                                }
                            }
                            TextButton(onClick = { fund = true }, enabled = enabled) { Text("Community fund") }
                            if (state.otherProviders.isNotEmpty()) {
                                TextButton(
                                    onClick = { if (!state.busy) moreOpen = true },
                                    enabled = enabled,
                                    modifier = Modifier.fillMaxWidth().testTag("moreSignInButton"),
                                ) { Text("More sign-in options") }
                            }
                        }
                        LoginMode.SIGN_UP -> SignUpForm(
                            state = state,
                            viewModel = viewModel,
                            onSubmit = {
                                focus.clearFocus()
                                viewModel.signUp()
                            },
                            onOpenPage = ::openPage,
                        )
                        LoginMode.CHECK_EMAIL -> CheckEmail(state = state, viewModel = viewModel)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth().bringIntoViewRequester(status),
                    horizontalArrangement = Arrangement.spacedBy(Grid.gutter, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (state.busy || state.verificationChecking) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp))
                    }
                    if (state.status.isNotEmpty()) {
                        Text(
                            state.status,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (state.statusIsError) c.error else c.textSecondary,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }

                if (state.formVisible && state.mode == LoginMode.SIGN_IN) {
                    TextButton(onClick = viewModel::showSignUp, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
                        Text("Create an account", textAlign = TextAlign.Center)
                    }
                }
            }
        }
    }

    if (moreOpen) {
        AlertDialog(
            onDismissRequest = { moreOpen = false },
            title = { Text("Sign in with") },
            confirmButton = {
                for (p in state.otherProviders) {
                    TextButton(onClick = {
                        moreOpen = false
                        open(viewModel.providerSignInUrl(p.name))
                    }) { Text(p.label) }
                }
            },
            dismissButton = { TextButton(onClick = { moreOpen = false }) { Text("Cancel") } },
        )
    }

    if (state.guidelinesVisible) {
        AlertDialog(
            onDismissRequest = {},
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
            title = { Text("Community Guidelines") },
            text = {
                AlertMessage(
                    "This device asks once before opening chat. Cancel signs you out. IRC Fiber has zero tolerance for objectionable content and abusive users. By continuing you " +
                        "agree to the Terms of Use. Long-press any message, or tap a member, to report or block.",
                )
            },
            confirmButton = {
                TextButton(onClick = { viewModel.answerGuidelines(true) }) { Text("Agree") }
                TextButton(onClick = { openPage("terms") }) { Text("Read Terms") }
            },
            dismissButton = { TextButton(onClick = { viewModel.answerGuidelines(false) }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Wordmark(size: Int) {
    val c = LocalFiberIrcColors.current
    Text(
        buildAnnotatedString {
            withStyle(SpanStyle(color = c.heading)) { append("IRC") }
            withStyle(SpanStyle(color = c.fiber)) { append("Fiber") }
        },
        fontSize = size.sp,
        fontWeight = FontWeight.SemiBold,
        textAlign = TextAlign.Center,
    )
}

/** The logo tile, the IRCFiber wordmark and the subtitle (LoginViewController's header). */
@Composable
private fun LoginHeader(heading: String?, title: String?) {
    val c = LocalFiberIrcColors.current
    Column(
        modifier = Modifier.fillMaxWidth().padding(bottom = Grid.margin),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Grid.gutter),
    ) {
        LogoTile()
        Wordmark(24)
        if (heading != null) {
            Text(heading, style = MaterialTheme.typography.headlineSmall, color = c.heading, textAlign = TextAlign.Center)
        }
        if (title != null) {
            Text(title, style = MaterialTheme.typography.bodySmall, color = c.textSecondary, textAlign = TextAlign.Center)
        }
    }
}

/** The cyan gradient tile with the two-strand fiber mark (Theme.logoTile). */
@Composable
private fun LogoTile() {
    Canvas(Modifier.size(56.dp).clip(RoundedCornerShape(14.dp))) {
        drawRect(Brush.linearGradient(listOf(Color(0xFFA5F3FC), Color(0xFF67E8F9), Color(0xFF0E7490)), start = Offset.Zero, end = Offset(size.width, size.height)))
        val dark = Color(0xFF06202A)
        val w = 4.dp.toPx()
        for (x in listOf(size.width * 23f / 56f, size.width * 33f / 56f)) {
            drawLine(dark, Offset(x, size.height * 14f / 56f), Offset(x, size.height * 42f / 56f), strokeWidth = w, cap = StrokeCap.Round)
        }
    }
}

/**
 * Username, email and password for a new account. Only emptiness is left to [LoginViewModel.signUp]; grammar,
 * email, length and availability are the server's to judge, and its message lands in the status row. Every
 * control locks while the registration request runs.
 */
@Composable
private fun ColumnScope.SignUpForm(
    state: LoginUiState,
    viewModel: LoginViewModel,
    onSubmit: () -> Unit,
    onOpenPage: (String) -> Unit,
) {
    val enabled = !state.busy
    var passwordShown by rememberSaveable { mutableStateOf(false) }
    FieldCaption("Username")
    OutlinedTextField(
        value = state.username,
        onValueChange = viewModel::setUsername,
        placeholder = { Text("nick") },
        singleLine = true,
        enabled = enabled,
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Ascii,
            imeAction = ImeAction.Next,
        ),
        modifier = Modifier.fillMaxWidth().testTag("signupUsername").semantics { contentType = ContentType.NewUsername },
    )
    FieldCaption("Email")
    OutlinedTextField(
        value = state.email,
        onValueChange = viewModel::setEmail,
        singleLine = true,
        enabled = enabled,
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Email,
            imeAction = ImeAction.Next,
        ),
        modifier = Modifier.fillMaxWidth().testTag("signupEmail").semantics { contentType = ContentType.EmailAddress },
    )
    FieldCaption("Password")
    OutlinedTextField(
        value = state.password,
        onValueChange = viewModel::setPassword,
        placeholder = { Text("At least 8 characters") },
        singleLine = true,
        enabled = enabled,
        visualTransformation = if (passwordShown) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = {
            IconButton(onClick = { passwordShown = !passwordShown }) {
                Icon(
                    if (passwordShown) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                    contentDescription = if (passwordShown) "Hide password" else "Show password",
                )
            }
        },
        keyboardOptions = KeyboardOptions(
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Password,
            imeAction = ImeAction.Go,
        ),
        keyboardActions = KeyboardActions(onGo = { onSubmit() }),
        modifier = Modifier.fillMaxWidth().testTag("signupPassword").semantics { contentType = ContentType.NewPassword },
    )
    Text(
        "By creating an account, you agree to the Terms of Use and Privacy Policy.",
        style = MaterialTheme.typography.bodySmall,
        color = LocalFiberIrcColors.current.textSecondary,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth(),
    )
    Row(modifier = Modifier.fillMaxWidth()) {
        TextButton(onClick = { onOpenPage("terms") }, enabled = enabled, modifier = Modifier.weight(1f).testTag("signupTerms")) {
            Text("Terms of Use")
        }
        TextButton(onClick = { onOpenPage("privacy") }, enabled = enabled, modifier = Modifier.weight(1f).testTag("signupPrivacy")) {
            Text("Privacy Policy")
        }
    }
    Button(
        onClick = onSubmit,
        enabled = enabled,
        color = LocalFiberIrcColors.current.submitGreen,
        modifier = Modifier.fillMaxWidth().heightIn(min = Grid.tapTarget).testTag("signupSubmit"),
    ) { Text("Create account") }
    TextButton(onClick = viewModel::showSignIn, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
        Text("Already have an account? Sign in", textAlign = TextAlign.Center)
    }
}

/**
 * The confirmation wait: the accepted address and a reminder that the emailed link works from any device.
 * A background status check never locks the exits; only the sign-in hand-off ([LoginUiState.busy]) does.
 */
@Composable
private fun ColumnScope.CheckEmail(state: LoginUiState, viewModel: LoginViewModel) {
    val enabled = !state.busy
    Text(
        "We sent a confirmation link to ${state.pendingEmail}. Open it on this or any other device " +
            "to finish creating your account.",
        style = MaterialTheme.typography.bodyMedium,
        color = LocalFiberIrcColors.current.textPrimary,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().testTag("signupWaiting"),
    )
    Button(
        onClick = viewModel::pollSignupNow,
        enabled = state.verificationPhase != VerificationPhase.MANUAL_SIGN_IN && !state.verificationChecking,
        modifier = Modifier.fillMaxWidth().heightIn(min = Grid.tapTarget).padding(top = Grid.margin).testTag("signupCheck"),
    ) { Text("Check verification") }
    TextButton(
        onClick = viewModel::editSignupDetails,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().heightIn(min = Grid.tapTarget).testTag("signupEdit"),
    ) { Text("Edit details") }
    TextButton(
        onClick = viewModel::showSignIn,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().testTag("signupSignIn"),
    ) { Text("Already confirmed? Sign in", textAlign = TextAlign.Center) }
}

/** Opens [url] in a Chrome Custom Tab; false when no browser can. */
fun openCustomTab(context: Context, url: String): Boolean = try {
    CustomTabsIntent.Builder().build().launchUrl(context, Uri.parse(url))
    true
} catch (_: ActivityNotFoundException) {
    false
}
