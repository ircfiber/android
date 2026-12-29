package com.kevinpostal.fiberirc.ui.shell

/**
 * AgentBot occupies its own slot only when the signed-in owner enabled it.
 */
enum class HubTab {
    HOME,
    PEOPLE,
    ACTIVITY,
    AGENTBOT,
    VOICE;

    /** Bottom-bar label. */
    val title: String
        get() = when (this) {
            HOME -> "Home"
            PEOPLE -> "People"
            ACTIVITY -> "Activity"
            AGENTBOT -> "AgentBot"
            VOICE -> "Voice"
        }

    /** Compose test tag for the tab button. */
    val testTag: String
        get() = when (this) {
            HOME -> "hubTabHome"
            PEOPLE -> "hubTabPeople"
            ACTIVITY -> "hubTabActivity"
            AGENTBOT -> "hubTabAgentBot"
            VOICE -> "hubTabVoice"
        }
}

internal fun visibleHubTabs(agentEnabled: Boolean) = HubTab.entries.filter { it != HubTab.AGENTBOT || agentEnabled }
/** A place a hub tab's back stack can hold: a buffer's thread, or a voice room. */
sealed interface HubRoute {
    /** The full thread of [key]'s buffer (the pitch's second tap). */
    data class Thread(val key: BufferKey) : HubRoute

    /** A voice room screen inside the Voice tab. */
    data class Room(val roomId: String) : HubRoute

    /** A person screen inside the People tab (Phase 5 expands it to Chat | About). */
    data class Person(val rowKey: String) : HubRoute
}
