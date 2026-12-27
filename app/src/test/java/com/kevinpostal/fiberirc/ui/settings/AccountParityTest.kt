package com.kevinpostal.fiberirc.ui.settings

import com.kevinpostal.fiberirc.data.api.BufferPrefValue
import com.kevinpostal.fiberirc.data.api.Me
import com.kevinpostal.fiberirc.data.irc.LinkOpener
import com.kevinpostal.fiberirc.data.prefs.DeviceSettings
import com.kevinpostal.fiberirc.data.prefs.WelcomeProgress
import com.kevinpostal.fiberirc.data.prefs.applyingProfile
import com.kevinpostal.fiberirc.data.prefs.clientKeys
import com.kevinpostal.fiberirc.ui.shell.AccountLink
import com.kevinpostal.fiberirc.ui.shell.settingsRoute
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Test

class AccountParityTest {
    @Test fun enrollmentDoesNotReopenFromStaleProgressOrLeakAcrossAccounts() {
        fun me(step: Int, revision: Long, status: String = "pending") = Me("one", "user", prefVersion = revision, welcomeTour = buildJsonObject {
            put("version", 1); put("step", step); put("status", status)
        })
        val guide = WelcomeProgress()
        guide.load(me(5, 3))
        assertEquals(6, guide.step.value)
        guide.load(me(0, 1))
        assertEquals(6, guide.step.value)
        guide.load(me(6, 4, "completed"))
        guide.load(me(2, 5))
        assertNull(guide.step.value)
        guide.open()
        assertEquals(0, guide.step.value)
        guide.load(Me("two", "new"))
        assertNull(guide.step.value)
    }

    @Test fun unsavedTourContinuationIsLocalAndCannotReenrollTheUser() {
        val guide = WelcomeProgress()
        val me = Me("one", "user", welcomeTour = buildJsonObject {
            put("version", 1); put("step", 1); put("status", "pending")
        })
        guide.load(me)
        guide.continueLocally(2, "pending")
        guide.load(me.copy(prefVersion = 2))
        assertEquals(2, guide.step.value)
        guide.continueLocally(7, "completed")
        assertNull(guide.step.value)
        guide.open()
        assertEquals(1, guide.step.value)
    }

    @Test fun invitationAndSettingsLinksCannotCrossOriginsOrConsumeAmbiguousTokens() {
        val site = "https://ircfiber.com"
        assertEquals("locked", AccountLink.parse("$site/invite?token=locked", site)?.token)
        assertNull(AccountLink.parse("$site/invite?token=a&token=b", site))
        assertNull(AccountLink.parse("$site@evil.com/unsubscribe?token=abc", site))
        assertNull(AccountLink.parse("http://ircfiber.com/invite?token=abc", site))
        assertEquals(SettingsRoute.NOTIFICATIONS, settingsRoute("$site/?/settings=notifications", site))
        assertEquals(SettingsRoute.DISPLAY, settingsRoute("$site/?/settings", site))
        assertEquals(SettingsRoute.DISPLAY, settingsRoute("$site/?/settings=design", site))
        assertEquals(SettingsRoute.CHAT, settingsRoute("$site/?/settings=chat", site))
        assertEquals(SettingsRoute.IRC_ACCOUNT, settingsRoute("$site/?/settings=ircAccount", site))
        assertEquals(SettingsRoute.SERVICES, settingsRoute("$site/?/settings=services", site))
        assertNull(settingsRoute("$site/?/settings=services&/settings=account", site))
        assertNull(settingsRoute("https://ircfiber.com.evil.org/?/settings=account", site))
    }

    @Test fun overrideResetScopeRetainsExplicitMentionsAndColonsInChatNames() {
        val rows = notificationOverrides(mapOf("n" to "Network"), mapOf("n" to "all"), mapOf(
            "n:#a:b" to mapOf("mute" to BufferPrefValue.Bool(false)),
            "n:_server" to mapOf("mute" to BufferPrefValue.Bool(true)),
            "n:#other" to mapOf("showAvatars" to BufferPrefValue.Bool(false)),
        ))
        assertEquals(listOf("Network", "#a:b"), rows.map { it.label })
        assertEquals(listOf("all", "mentions"), rows.map { it.level })
    }

    @Test fun strippingTrackersKeepsFragmentsChatPunctuationAndUnrelatedUrls() {
        val text = "See (https://example.org/a?utm_source=test&id=7#section), https://b.net/?gclid=z. https://c.org/?x=ok"
        assertEquals("See (https://example.org/a?id=7#section), https://b.net/. https://c.org/?x=ok", LinkOpener.cleanMessage(text))
    }

    @Test fun compactLayoutDoesNotForceInlineAuthorsOrOverwriteCompactMode() {
        val profile = buildJsonObject { put("compactMode", false); put("messageLayout", "compact"); put("markAwayWhenInactive", true); put("awayAfterMinutes", 30) }
        val adopted = DeviceSettings().applyingProfile(profile)
        assertTrue(adopted.nicknamesOnSeparateLine)
        assertFalse(adopted.compactSpacing)
        assertTrue(adopted.markAwayWhenInactive)
        assertEquals(30, adopted.awayAfterMinutes)
        assertEquals(profile["messageLayout"], adopted.clientKeys()["messageLayout"])
    }
}
