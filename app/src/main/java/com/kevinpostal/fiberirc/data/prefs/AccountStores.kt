package com.kevinpostal.fiberirc.data.prefs

import com.kevinpostal.fiberirc.data.api.Me

/**
 * The stores `/api/me` feeds, and the order they load and reset in (`LoginViewController.connect`,
 * `SessionViewController.refreshAccount`, `SessionActions.forgetAccount`). The notification policy's highlight
 * settings flow into [accountSettings], where the chat's highlight matcher reads them.
 */
class AccountStores(
    val accountSettings: AccountSettingsStore,
    val notificationPrefs: NotificationPrefsStore,
    val notificationPolicy: NotificationPolicyStore,
    val pinList: PinListStore,
    val archiveList: ArchiveListStore,
    val blockList: BlockListStore,
    val networkLayout: NetworkLayoutStore,
    val bufferPrefs: BufferPrefsStore,
) {
    init {
        notificationPolicy.onHighlightChanged = accountSettings::adoptPolicyHighlight
    }

    private var owner: String? = null
    private var version = -1L

    fun loadAtLogin(me: Me) {
        if (owner != null && owner != me.id) resetAccount()
        owner = me.id
        reloadFromMe(me)
    }

    internal fun reloadFromHub(me: Me, removal: Long) {
        if (owner != me.id || me.prefVersion < version) return
        if (removal > 0) accountSettings.clientProfile?.deviceRemoved(me, removal)
        reloadFromMe(me)
    }

    /** Foreground and socket snapshots can arrive in reverse order. */
    fun reloadFromMe(me: Me) {
        if (owner != null && owner != me.id || me.prefVersion < version) return
        owner = me.id
        version = me.prefVersion
        me.ignores?.let(blockList::refresh)
        pinList.load(me.pinnedChannels)
        archiveList.load(me.archivedChannels)
        networkLayout.load(me)
        accountSettings.load(me)
        notificationPrefs.load(me)
        notificationPolicy.load(me)
        bufferPrefs.load(me.bufferPrefs)
    }

    /** Sign-out and account deletion: nothing of the account stays cached. */
    fun resetAccount() {
        owner = null
        version = -1L
        blockList.load(null)
        accountSettings.reset()
        notificationPrefs.reset()
        notificationPolicy.reset()
        pinList.reset()
        archiveList.reset()
        networkLayout.reset()
        bufferPrefs.reset()
    }
}
