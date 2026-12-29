package com.kevinpostal.fiberirc

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.kevinpostal.fiberirc.data.Deps
import com.kevinpostal.fiberirc.data.SessionStart
import com.kevinpostal.fiberirc.data.irc.IrcSessionState
import com.kevinpostal.fiberirc.ui.login.LoginScreen
import com.kevinpostal.fiberirc.ui.login.LoginViewModel
import com.kevinpostal.fiberirc.ui.login.LoginViewModelFactory
import com.kevinpostal.fiberirc.ui.shell.AgentBotReviewHost
import com.kevinpostal.fiberirc.ui.shell.AgentHomeProvider
import com.kevinpostal.fiberirc.ui.shell.AppRouter
import com.kevinpostal.fiberirc.ui.shell.SessionActions
import com.kevinpostal.fiberirc.ui.shell.SessionHost
import com.kevinpostal.fiberirc.ui.theme.FiberIrcTheme
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import com.kevinpostal.fiberirc.ui.update.UpdateNoticeHost
import kotlinx.coroutines.launch

/**
 * Root activity: the sign-in flow until the process's session ([Deps.session]) exists, then the signed-in shell
 * ([SessionHost]); sign-out and rejected credentials return to sign-in. The session outlives this activity, so
 * recreating or reopening it shows the same connections. Also the target of the OAuth return (`fiberirc://auth`),
 * buffer links, conversation shortcuts and `irc(s)://` / App Links ([AppRouter]).
 */
class MainActivity : ComponentActivity() {
    private val deps: Deps get() = (application as FiberIrcApp).deps
    private var talkKey: Int? = null
    internal val voicePip = androidx.compose.runtime.mutableStateOf(false)
    internal var pipSource: com.kevinpostal.fiberirc.data.voice.VideoTileKey? = null

    override fun onPictureInPictureModeChanged(inPictureInPictureMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(inPictureInPictureMode, newConfig)
        voicePip.value = inPictureInPictureMode
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) { talkKey = null; deps.voice.releaseTalk(true) }
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.keyCode == talkKey) {
            if (event.action == android.view.KeyEvent.ACTION_UP) { talkKey = null; deps.voice.releaseTalk(event.isCanceled) }
            return true
        }
        // Never intercept typing, activated controls, modified keys, or key repeats.
        if (super.dispatchKeyEvent(event)) return true
        val state = deps.voice.state.value
        if (!hasWindowFocus() || !state.media.pushToTalk || state.muted || event.repeatCount != 0 ||
            !event.hasNoModifiers() || event.action != android.view.KeyEvent.ACTION_DOWN ||
            getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.isAcceptingText == true) return false
        val wanted = when (state.media.key) {
            "V" -> android.view.KeyEvent.KEYCODE_V
            "B" -> android.view.KeyEvent.KEYCODE_B
            else -> android.view.KeyEvent.KEYCODE_SPACE
        }
        if (event.keyCode != wanted) return false
        talkKey = wanted; deps.voice.pressTalk(); return true
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Passkey sheets (encryption backup/unlock) present over this activity; released on its destroy.
        deps.passkeys.attach(this)
        deps.playUpdateFlow.attach(this)
        // A recreated activity's launch intent was already handled.
        if (savedInstanceState == null) AppRouter.handle(intent)
        handleCallExtras(intent)
        if (intent.getBooleanExtra(com.kevinpostal.fiberirc.data.voice.VoiceConnectionService.OPEN_AUDIO, false)) deps.voice.openAudio()
        setContent {
            androidx.compose.foundation.layout.Box {
                FiberIrcRoot(deps)
                if (voicePip.value) com.kevinpostal.fiberirc.ui.voice.VoicePip(deps.voice, pipSource)
            }
        }
    }

    /**
     * Call handoffs: `fiberirc.answerCall` answers through `CallCenter` (HubScaffold shows the call
     * room once the join lands); a missed-call tap routes to that person screen once the session is up.
     */
    private fun handleCallExtras(intent: Intent?) {
        if (intent == null) return
        intent.getStringExtra(com.kevinpostal.fiberirc.data.calls.CallIntents.EXTRA_ANSWER_CALL)?.let { id ->
            intent.removeExtra(com.kevinpostal.fiberirc.data.calls.CallIntents.EXTRA_ANSWER_CALL)
            lifecycleScope.launch { runCatching { deps.callCenter.answer(id) } }
        }
        val networkId = intent.getStringExtra(com.kevinpostal.fiberirc.data.calls.CallIntents.EXTRA_PERSON_NETWORK)
        val nick = intent.getStringExtra(com.kevinpostal.fiberirc.data.calls.CallIntents.EXTRA_PERSON_NICK)
        if (networkId != null && nick != null) {
            intent.removeExtra(com.kevinpostal.fiberirc.data.calls.CallIntents.EXTRA_PERSON_NETWORK)
            intent.removeExtra(com.kevinpostal.fiberirc.data.calls.CallIntents.EXTRA_PERSON_NICK)
            AppRouter.openPerson(networkId, nick)
        }
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        (deps.session.value as? IrcSessionState.Session)?.manager?.e2ee?.activityNow()
    }

    override fun onResume() {
        super.onResume()
        deps.resumeIrcConnections()
        lifecycleScope.launch { deps.appUpdates.onForeground() }
    }

    /** `fiberirc://auth` → the login screen; buffer, `irc(s)://` and `/irc/…` App Links → the session. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        AppRouter.handle(intent)
        handleCallExtras(intent)
        if (intent.getBooleanExtra(com.kevinpostal.fiberirc.data.voice.VoiceConnectionService.OPEN_AUDIO, false)) deps.voice.openAudio()
    }
}

@Composable
private fun FiberIrcRoot(deps: Deps) {
    val language by deps.accountSettings.language.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val system = LocalConfiguration.current
    val resources = remember(language, system, context) {
        val tag = language.ifBlank {
            (0 until system.locales.size()).firstNotNullOfOrNull { i ->
                val locale = system.locales[i]
                val code = if (locale.language == "pt") "pt-BR" else if (locale.language == "in") "id" else locale.language
                code.takeIf { it.isNotBlank() && it in com.kevinpostal.fiberirc.data.prefs.AccountSettingsStore.languages }
            } ?: "en"
        }
        val config = android.content.res.Configuration(system).apply { setLocale(java.util.Locale.forLanguageTag(tag)) }
        context.createConfigurationContext(config).resources
    }
    CompositionLocalProvider(LocalResources provides resources, LocalConfiguration provides resources.configuration) {
        SessionRoot(deps)
    }
}

@Composable
private fun SessionRoot(deps: Deps) {
    val appearance by deps.displaySettings.appearance.collectAsStateWithLifecycle()
    val state by deps.session.collectAsStateWithLifecycle()
    FiberIrcTheme(appearance = appearance) {
        Box(Modifier.fillMaxSize().background(LocalFiberIrcColors.current.background)) {
            when (val screen = state) {
                is IrcSessionState.Login -> Login(deps, screen, onSession = deps::startSession)
                is IrcSessionState.Session -> {
                    val context = LocalContext.current
                    val actions = remember(screen) {
                        SessionActions(
                            context, deps.api, deps.accountStores, deps.push::unregister, deps::showLogin,
                            e2ee = screen.manager.e2ee,
                        )
                    }
                    AgentHomeProvider(deps, screen) {
                        SessionHost(deps, screen.manager, actions)
                        AgentBotReviewHost(deps, screen)
                    }
                }
            }
            com.kevinpostal.fiberirc.ui.shell.SubscriptionAction(deps.api, state is IrcSessionState.Session) {
                deps.api.me().onSuccess { deps.notificationPolicy.load(it) }
            }
            UpdateNoticeHost(deps.appUpdates, deps.playUpdateFlow)
        }
    }
}

/**
 * The sign-in flow: resumes a stored session first (the form stays hidden while `/api/me` answers), takes the
 * `fiberirc://auth` hand-off of social sign-in, then hands the session's connections to [onSession].
 */
@Composable
private fun Login(deps: Deps, screen: IrcSessionState.Login, onSession: (SessionStart) -> Unit) {
    val context = LocalContext.current
    val login: LoginViewModel = viewModel(
        key = "login-${screen.generation}",
        factory = LoginViewModelFactory(
            context, deps.api, deps.accountStores, deps.deviceSettings, { deps.deviceIdentity.id },
            screen.notice, screen.resumeStoredSession,
        ),
    )
    val authRedirect by AppRouter.pendingAuthRedirect.collectAsStateWithLifecycle()
    LaunchedEffect(login, authRedirect) {
        val uri = authRedirect ?: return@LaunchedEffect
        login.handleAuthRedirect(Uri.parse(uri))
        AppRouter.consumeAuthRedirect(uri)
    }
    LoginScreen(login, deps.apiBaseUrl, onSession = onSession)
}
