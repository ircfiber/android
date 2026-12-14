package com.kevinpostal.fiberirc.ui.shell

/**
 * The hub's destinations, in rail order (the pitch: servers live in the Home strip, then these four tabs).
 * Ports the web hub's rail order (`Home · People · Activity · Voice`).
 */
enum class HubTab {
    HOME,
    PEOPLE,
    ACTIVITY,
    VOICE;

    /** Bottom-bar label. */
    val title: String
        get() = when (this) {
            HOME -> "Home"
            PEOPLE -> "People"
            ACTIVITY -> "Activity"
            VOICE -> "Voice"
        }

    /** Compose test tag for the tab button. */
    val testTag: String
        get() = when (this) {
            HOME -> "hubTabHome"
            PEOPLE -> "hubTabPeople"
            ACTIVITY -> "hubTabActivity"
            VOICE -> "hubTabVoice"
        }
}

/** A place a hub tab's back stack can hold: a buffer's thread, or a voice room. */
sealed interface HubRoute {
    /** The full thread of [key]'s buffer (the pitch's second tap). */
    data class Thread(val key: BufferKey) : HubRoute

    /** A voice room screen inside the Voice tab. */
    data class Room(val roomId: String) : HubRoute

    /** A person screen inside the People tab (Phase 5 expands it to Chat | About). */
    data class Person(val rowKey: String) : HubRoute
}
