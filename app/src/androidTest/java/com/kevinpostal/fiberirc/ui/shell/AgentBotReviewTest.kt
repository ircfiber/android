package com.kevinpostal.fiberirc.ui.shell

import android.app.KeyguardManager
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.data.api.AgentBotFailure.Companion.CHANGED
import com.kevinpostal.fiberirc.data.api.agentString
import com.kevinpostal.fiberirc.ui.chat.AgentQuickRun
import com.kevinpostal.fiberirc.ui.chat.VerifiedReceipt
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.test.espresso.Espresso.closeSoftKeyboard
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kevinpostal.fiberirc.data.api.AgentBotFailure
import com.kevinpostal.fiberirc.data.api.AgentDecision
import com.kevinpostal.fiberirc.data.api.AgentQuestion
import com.kevinpostal.fiberirc.data.api.AgentRun
import com.kevinpostal.fiberirc.data.api.SiteApi
import com.kevinpostal.fiberirc.ui.theme.FiberIrcTheme
import java.io.File
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

// Archive only this fixture's window, never other apps, notifications or system dialogs.
internal fun SemanticsNodeInteraction.captureAgent(state: String) {
    val directory = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let(::File) ?: return
    check(directory.isDirectory || directory.mkdirs())
    val screen = captureToImage().asAndroidBitmap()
    try {
        File(directory, "AgentBotReviewTest-$state.png").outputStream().use {
            check(screen.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    } finally {
        screen.recycle()
    }
}

@RunWith(AndroidJUnit4::class)
class AgentBotReviewTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val question = AgentQuestion("11111111-1111-4111-8111-111111111111", 4, "publish", "Open the reviewed pull request?",
        buildJsonObject { put("branch", "fix-123") }, true, false, false, "pending")
    private val run = AgentRun("864", "22222222-2222-4222-8222-222222222222", "#dev", "waiting", "Fix slow pages",
        false, question, JsonArray(listOf(buildJsonObject { put("result", "18 tests passed") })), 152300)
    private val loads = mutableListOf<AgentDecision?>()

    private fun show(action: String? = null, requested: Boolean = false, load: suspend (AgentDecision?) -> AgentRun) {
        compose.setContent {
            FiberIrcTheme {
                AgentBotReview(run.id, { action }, requested, { decision -> loads.add(decision); load(decision) }, {})
            }
        }
    }

    private fun capture(state: String) = compose.onRoot().captureAgent(state)

    private fun workspace(width: Int, site: OfflineAgentWorkspace) {
        compose.setContent {
            FiberIrcTheme {
                DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(width.dp, 820.dp))) {
                    CompositionLocalProvider(LocalAgentHome provides site.home) { AgentWorkspace(site.home) }
                }
            }
        }
        compose.onNodeWithTag("agentSession184").performClick()
        compose.onNodeWithTag("agentConversation").assertIsDisplayed()
    }

    @Test fun quickRunUsesOnlyTheAuthorizedTurnAndExpandsRealCommandOutput() {
        val site = OfflineAgentWorkspace()
        val verified = VerifiedReceipt(site.firstTurn(), collapsed = false, showOutput = true)
        compose.setContent {
            FiberIrcTheme {
                CompositionLocalProvider(LocalAgentHome provides site.home) { AgentQuickRun(verified) }
            }
        }
        compose.onNodeWithText("Found notes.txt.").assertIsDisplayed()
        compose.onNodeWithText("total 4", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Show output").performClick()
        compose.onNodeWithText("total 4", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Corrected the spelling.").assertDoesNotExist()
        capture("quick-result")
    }

    @Test fun phoneQueueConflictPreservesDraftThenOpensExactReview() {
        val site = OfflineAgentWorkspace()
        workspace(375, site)
        compose.onNodeWithTag("agentSessionList").assertDoesNotExist()
        compose.onNodeWithTag("agentComposer").performTextInput("Check again")
        closeSoftKeyboard()
        compose.onNodeWithText("Queue").assertIsEnabled().performClick()
        compose.onNodeWithText(CHANGED).assertIsDisplayed()
        compose.onNodeWithTag("agentComposer").assertTextContains("Check again")
        assertEquals("queue", site.requests.single { it.first.endsWith("/turns") }.second.agentString("mode"))
        capture("phone-queue-conflict")
        compose.onNodeWithText("Review").performClick()
        compose.onNodeWithTag("agentReviewEvidence").performScrollToNode(hasText("+hello", substring = true))
        compose.onNodeWithText("+hello", substring = true).assertIsDisplayed()
        capture("phone-review")
        compose.onNodeWithText("Chat").performClick()
        compose.onNodeWithText("Plan").performClick()
        compose.onNodeWithText("Calls by Proofreader").assertExists()
        assertTrue(site.requests.none { it.first.endsWith("/answer") })
    }

    @Test fun tabletKeepsListBesideRunAndRechecksDraftAfterSiteConfirmation() {
        val site = OfflineAgentWorkspace().apply { draftReview() }
        workspace(1280, site)
        compose.onNodeWithTag("agentSessionList").assertIsDisplayed()
        compose.onNodeWithText("Review").performClick()
        compose.onNodeWithText("sample/notes").assertIsDisplayed()
        capture("tablet-draft")
        compose.onNodeWithTag("agentReviewEvidence").performScrollToNode(hasText("IRC Fiber password"))
        compose.onNodeWithText("IRC Fiber password").performTextInput("fixture")
        closeSoftKeyboard()
        compose.onNodeWithText("Confirm identity and review again").performScrollTo().assertIsDisplayed().assertIsEnabled().performClick()
        capture("tablet-after-identity")
        compose.onNodeWithText("Confirmed. Review the exact request again before deciding.").assertIsDisplayed()
        compose.onNodeWithTag("agentReviewEvidence").performScrollToNode(hasText("Request changes"))
        compose.onNodeWithText("Request changes").assertIsDisplayed()
        assertTrue(site.requests.none { it.first.endsWith("/answer") })
    }

    @Test fun offlineComputerKeepsHistoryReadableButCannotResume() {
        val site = OfflineAgentWorkspace().apply { progress(connected = false) }
        workspace(375, site)
        compose.onNodeWithText("Computer offline", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Resume").assertIsNotEnabled()
        compose.onNodeWithText("Earlier messages").assertExists()
        capture("offline")
    }

    @Test fun inProgressThreadOffersSteeringAndExplicitQueueWithoutLoadingEarlierWork() {
        val site = OfflineAgentWorkspace().apply { progress(connected = true) }
        workspace(430, site)
        compose.onNodeWithText("Steer").assertIsDisplayed()
        compose.onNodeWithText("Queue").assertIsDisplayed()
        compose.onNodeWithText("Checked the fixture folders.", substring = true).assertIsDisplayed()
        assertTrue(site.requests.none { it.first.endsWith("/history") })
        capture("running")
    }

    @Test fun privateStartUsesOnlySelectedTarget() {
        val site = OfflineAgentWorkspace()
        compose.setContent { FiberIrcTheme { AgentWorkspace(site.home) } }
        compose.onNodeWithText("New session").performClick()
        compose.onNodeWithTag("agentTask").performTextInput("Check formatting")
        compose.onNodeWithText("Start privately").performScrollTo().performClick()
        compose.onNodeWithTag("agentConversation").assertIsDisplayed()
        val request = site.requests.single { it.first == "sessions" }.second
        assertEquals("testepoch", request.agentString("expectedEpoch"))
        assertEquals("Check formatting", request.agentString("text"))
        assertEquals("#workshop", request.agentString("channel"))
    }
    @Test fun reviewShowsExactProposalAndHidesPrivateEventsUntilOpened() {
        show { run }
        compose.onNodeWithText("Fix slow pages").assertIsDisplayed()
        compose.onNodeWithText("fix-123", substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("18 tests passed", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Show run details").performScrollTo().performClick()
        compose.onNodeWithText("18 tests passed", substring = true).performScrollTo().assertIsDisplayed()
        capture("details")
        assertEquals(listOf<AgentDecision?>(null), loads)
    }

    @Test fun supersededAndPendingQuestionsHaveNoActions() {
        var snapshot = run.copy(question = question.copy(state = "superseded"))
        show { snapshot }
        compose.onNodeWithText("This request isn't open for your answer.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Open it").assertDoesNotExist()
        capture("superseded")
        snapshot = run.copy(question = question.copy(pending = true))
        compose.onNodeWithText("Refresh").performClick()
        compose.onNodeWithText("Waiting for confirmation", substring = true).assertIsDisplayed()
        capture("pending")
        compose.onNodeWithText("Not now").assertDoesNotExist()
        assertTrue(loads.all { it == null })
    }

    @Test fun missingSessionDoesNotReplayActionOnLoginOrRefresh() {
        show(requested = true) { run }
        compose.onNodeWithText("No answer sent", substring = true).assertIsDisplayed()
        capture("signed-out")
        compose.onNodeWithText("Refresh").performClick()
        compose.onNodeWithText("Open it").performScrollTo().assertIsDisplayed()
        assertEquals(listOf(null, null), loads)
    }

    @Test fun switchedAccountCannotLoadEarlierPrivateDetails() {
        val api = SiteApi(OkHttpClient.Builder().addInterceptor { error("No request allowed") }.build(), "https://example.invalid")
            .agentBot("33333333-3333-4333-8333-333333333333", "https://example.invalid", { false }) { false }
        show { api.load(run.id, null, it) }
        compose.onNodeWithText(AgentBotFailure.ACCOUNT).assertIsDisplayed()
        compose.onNodeWithText("Open it").assertDoesNotExist()
        compose.onNodeWithText("Fix slow pages").assertDoesNotExist()
        capture("wrong-account")
    }

    @Test fun noDeviceLockOpensReviewWithoutAnswer() {
        assumeFalse(compose.activity.getSystemService(KeyguardManager::class.java).isDeviceSecure)
        show(action = "yes", requested = true) { run }
        compose.onNodeWithText("Set up a device screen lock", substring = true).assertIsDisplayed()
        capture("lock-required")
        compose.onNodeWithText("Not now").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(listOf(null, null), loads)
    }

    @Test fun budgetConfirmationIsSeparateAndCancelable() {
        show { run.copy(question = question.copy(kind = "budget", summary = "Raise the spending limit?",
            inputs = buildJsonObject { put("amount", 2500000); put("scope", "run") })) }
        compose.onNodeWithText("$2.5").assertIsDisplayed()
        compose.onNodeWithText("2500000", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Review budget increase").performScrollTo().performClick()
        compose.onNodeWithText("Confirm $2.5").performScrollTo().assertIsDisplayed()
        capture("confirm-budget")
        compose.onNodeWithText("Cancel").performScrollTo().performClick()
        compose.onNodeWithText("Confirm $2.5").assertDoesNotExist()
        assertEquals(listOf<AgentDecision?>(null), loads)
    }
}
