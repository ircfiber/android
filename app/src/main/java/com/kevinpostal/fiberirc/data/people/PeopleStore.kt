package com.kevinpostal.fiberirc.data.people

import android.app.Application
import com.kevinpostal.fiberirc.data.api.SiteApi
import com.kevinpostal.fiberirc.data.calls.CallBackend

import com.kevinpostal.fiberirc.data.calls.CallReach
import com.kevinpostal.fiberirc.data.calls.CallsApi
import com.kevinpostal.fiberirc.data.irc.IrcBufferKind
import com.kevinpostal.fiberirc.data.irc.IrcClient
import com.kevinpostal.fiberirc.data.irc.IrcClientListener
import com.kevinpostal.fiberirc.data.irc.IrcFormatting
import com.kevinpostal.fiberirc.data.irc.IrcLineKind
import com.kevinpostal.fiberirc.data.irc.ircFold
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Friends, contacts and call reachability for one account (account-scoped like `VoiceRoomOwner`, state in
 * `StateFlow`). The owner binds an account, supplies the IRC clients and the ignore check; the UI assembles
 * directory rows via [directoryInput] and drives [refreshAvailability].
 */
class PeopleStore(
    private val app: Application,
    private val site: SiteApi,
    private val calls: CallBackend = CallsApi(site),
    private val scope: CoroutineScope = MainScope(),
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private val api = PeopleApi(site)

    private val _friends = MutableStateFlow<List<Friend>>(emptyList())
    val friends: StateFlow<List<Friend>> = _friends.asStateFlow()
    private val _contacts = MutableStateFlow<List<Contact>>(emptyList())
    val contacts: StateFlow<List<Contact>> = _contacts.asStateFlow()
    private val _availability = MutableStateFlow<Map<String, CallReach>>(emptyMap())
    val availability: StateFlow<Map<String, CallReach>> = _availability.asStateFlow()
    private val _loadError = MutableStateFlow<String?>(null)
    val loadError: StateFlow<String?> = _loadError.asStateFlow()
    private var accountId: String? = null
    private var clientsProvider: () -> List<IrcClient> = { latestClients }
    private var isIgnored: (String) -> Boolean = { false }
    /** 30-day on-device mention history for the bound account (created on bind, cleared on sign-out). */
    var mentions: com.kevinpostal.fiberirc.data.activity.MentionHistory? = null
        private set

    /** Last MONITOR presence per [contactKey], for online→offline transitions. */
    private val lastPresence = HashMap<String, Boolean?>()
    /** Friend ids whose account we already patched this process. */
    private val patchedAccounts = HashSet<String>()
    private val noteJobs = HashMap<String, Job>()
    private var availabilityJob: Job? = null

    val dismissedLinks: MutableSet<String>
        get() = app.getSharedPreferences("people_links", 0)
            .getStringSet("dismissed", emptySet()).orEmpty().toMutableSet()

    fun dismissLink(pair: String) {
        val prefs = app.getSharedPreferences("people_links", 0)
        prefs.edit().putStringSet("dismissed", dismissedLinks.apply { add(pair) }).apply()
    }

    fun setClientsProvider(provider: () -> List<IrcClient>) {
        clientsProvider = provider
        reobserve()
    }

    fun setIgnored(check: (String) -> Boolean) {
        isIgnored = check
    }

    private var observed: List<IrcClient> = emptyList()
    private var clientsJob: Job? = null
    private var latestClients: List<IrcClient> = emptyList()

    /** Presence transitions (online→offline patch, account backfill) for the watched friends. */
    private val listener = object : IrcClientListener {
        override fun presenceChanged(client: IrcClient) {
            onPresenceChanged(client)
        }
    }

    /**
     * Follows the session's clients: observes each for presence changes and rebuilds the watch list as
     * connections come and go. The owner calls this once per session.
     */
    fun trackClients(flow: StateFlow<List<IrcClient>>) {
        clientsJob?.cancel()
        clientsJob = scope.launch {
            flow.collect { clients ->
                latestClients = clients
                reobserve()
            }
        }
    }

    /** Binds the account: clears state, loads friends + contacts, and starts watching presence. */
    fun bind(account: String?) {
        if (accountId == account) return
        accountId = account
        _friends.value = emptyList()
        _contacts.value = emptyList()
        _availability.value = emptyMap()
        _loadError.value = null
        lastPresence.clear()
        patchedAccounts.clear()
        noteJobs.values.forEach { it.cancel() }
        noteJobs.clear()
        availabilityJob?.cancel()
        availabilityJob = null
        mentions?.clear()
        mentions = account?.let {
            com.kevinpostal.fiberirc.data.activity.MentionHistory(
                com.kevinpostal.fiberirc.data.activity.PrefsMentionStorage(app, it),
            )
        }
        reobserve()
        if (account != null) load()
    }

    private fun reobserve() {
        for (client in observed) {
            client.removeObserver(listener)
            mentions?.unobserve(client)
        }
        observed = if (accountId == null) emptyList() else clientsProvider()
        val history = mentions
        if (history != null) {
            history.isIgnored = isIgnored
            for (client in observed) {
                client.addObserver(listener)
                history.isHighlight = { line, nick ->
                    observed.any { it.isHighlight(line, nick) }
                }
                history.observe(client)
            }
        } else {
            for (client in observed) client.addObserver(listener)
        }
        applyMonitorToClients()
    }

    fun load() {
        if (accountId == null) return
        scope.launch {
            try {
                _friends.value = api.guarded { friends() }
                _contacts.value = api.guarded { contacts() }
                _loadError.value = null
                applyMonitorToClients()
            } catch (e: FriendException) {
                _loadError.value = e.error.name
            } catch (e: Exception) {
                _loadError.value = FriendError.FAILED.name
            }
        }
    }

    /** Adds `nick` on `networkId`; returns the friend and the server's `monitored` flag. */
    suspend fun add(networkId: String, nick: String): Result<Pair<Friend, Boolean>> {
        return try {
            val added = api.guarded { addFriend(networkId, nick) }
            _friends.value = (_friends.value.filterNot {
                ircFold(it.nick) == ircFold(nick) && it.networkId == networkId
            } + added.first).sortedWith(compareBy({ it.nick.lowercase() }, { it.nick }))
            applyMonitorToClients()
            Result.success(added)
        } catch (e: FriendException) {
            Result.failure(e)
        }
    }

    /** Removes a friend, restoring the list when the server refuses. */
    suspend fun remove(friend: Friend): Result<Unit> {
        val previous = _friends.value
        _friends.value = previous.filterNot { it.id == friend.id }
        applyMonitorToClients()
        return try {
            api.guarded { removeFriend(friend.id) }
            Result.success(Unit)
        } catch (e: FriendException) {
            _friends.value = previous
            applyMonitorToClients()
            Result.failure(e)
        }
    }

    /** Saves `note` after 800 ms idle; restores the previous note when the server refuses. */
    fun setNote(networkId: String, nick: String, note: String) {
        val key = contactKey(networkId, nick)
        noteJobs[key]?.cancel()
        noteJobs[key] = scope.launch {
            delay(800)
            val previous = _contacts.value
            val trimmed = note.take(500)
            val existing = previous.firstOrNull {
                it.networkId == networkId && ircFold(it.nick) == ircFold(nick)
            }
            if (existing != null) {
                _contacts.value = previous.map {
                    if (it == existing) it.copy(note = trimmed) else it
                }
            }
            try {
                val saved = api.guarded { setContactNote(networkId, nick, trimmed) }
                _contacts.value = _contacts.value.map {
                    if (it.networkId == networkId && ircFold(it.nick) == ircFold(nick)) saved else it
                }.let { list ->
                    if (existing == null && list.none { it.networkId == networkId && ircFold(it.nick) == ircFold(nick) }) {
                        list + saved
                    } else list
                }
            } catch (e: FriendException) {
                _contacts.value = previous
            }
        }
    }

    /** Links two directory members into one person; reloads contacts when the server refuses. */
    suspend fun link(a: ContactRef, b: ContactRef): Result<Unit> {
        val previous = _contacts.value
        return try {
            _contacts.value = api.guarded {
                linkContacts(a, b)
            }
            Result.success(Unit)
        } catch (e: FriendException) {
            _contacts.value = previous
            Result.failure(e)
        }
    }

    /** Unlinks a member; reloads contacts when the server refuses. */
    suspend fun unlink(networkId: String, nick: String): Result<Unit> {
        val previous = _contacts.value
        _contacts.value = previous.filterNot { it.networkId == networkId && ircFold(it.nick) == ircFold(nick) }
        return try {
            val saved = api.guarded { unlinkContact(networkId, nick) }
            _contacts.value = _contacts.value.filterNot {
                it.networkId == networkId && ircFold(it.nick) == ircFold(nick)
            } + saved
            Result.success(Unit)
        } catch (e: FriendException) {
            _contacts.value = previous
            Result.failure(e)
        }
    }

    /**
     * Refreshes dial reachability for `members` (capped at 200), debounced 1 s. Drive on People appear,
     * every 60 s while visible, and after the directory member set changes.
     */
    fun refreshAvailability(members: List<ContactRef>) {
        availabilityJob?.cancel()
        availabilityJob = scope.launch {
            delay(1000)
            if (accountId == null) return@launch
            val capped = members.distinctBy { contactKey(it.networkId, it.nick) }.take(200)
            if (capped.isEmpty()) {
                _availability.value = emptyMap()
                return@launch
            }
            try {
                val result = calls.callAvailability(capped)
                val map = HashMap<String, CallReach>()
                for (c in result.available) map[contactKey(c.networkId, c.nick)] = CallReach.AVAILABLE
                for (c in result.offline) map[contactKey(c.networkId, c.nick)] = CallReach.OFFLINE
                for (c in result.needsFriend) map[contactKey(c.networkId, c.nick)] = CallReach.NEEDS_FRIEND
                _availability.value = map
            } catch (e: Exception) {
                // Reachability is best-effort; the next refresh reconverges.
            }
        }
    }

    /**
     * Assembles [DirectoryInput] from the current clients (DM buffers, MONITOR presence, member accounts
     * and realnames), friends, contacts and recent calls. Badges come from `queryBadges`.
     */
    fun directoryInput(
        calls: List<com.kevinpostal.fiberirc.data.calls.CallView> = emptyList(),
        queryBadges: Map<String, Int> = emptyMap(),
        lastMessages: Map<String, DirChatLine> = defaultLastMessages(),
    ): DirectoryInput {
        val networks = clientsProvider().map { client ->
            val queries = client.buffers
                .filter { it.kind == IrcBufferKind.QUERY }
                .map { it.name }
                .distinctBy { ircFold(it) }
            val accounts = HashMap<String, String>()
            val realnames = HashMap<String, String>()
            for (buffer in client.buffers) {
                if (buffer.kind != IrcBufferKind.CHANNEL) continue
                for (member in buffer.members) {
                    accounts.putIfAbsent(member.nick, member.account)
                    if (member.realname.isNotEmpty()) realnames.putIfAbsent(member.nick, member.realname)
                }
            }
            DirNetwork(
                networkId = client.settings.networkId,
                name = client.settings.networkName,
                currentNick = client.nick,
                hasMonitor = client.monitorLimit != null,
                away = client.awaySnapshot(),
                accounts = accounts,
                realnames = realnames,
                queryNicks = queries,
            )
        }
        val presence = clientsProvider().associate { client ->
            client.settings.networkId to client.presenceSnapshot().mapValues { it.value as Boolean? }
        }
        return DirectoryInput(
            networks = networks,
            friends = _friends.value,
            contacts = _contacts.value,
            calls = calls,
            lastMessages = lastMessages,
            queryBadges = queryBadges,
            presence = presence,
            isIgnored = isIgnored,
        )
    }

    /** Newest non-ignored chat line per query buffer (formatting-stripped, own nick marked). */
    fun defaultLastMessages(): Map<String, DirChatLine> {
        val out = HashMap<String, DirChatLine>()
        for (client in clientsProvider()) {
            if (isIgnored(client.nick)) continue
            for (buffer in client.buffers) {
                if (buffer.kind != IrcBufferKind.QUERY) continue
                val lines = buffer.lines
                for (i in lines.indices.reversed()) {
                    val line = lines[i]
                    if (line.kind != IrcLineKind.MESSAGE && line.kind != IrcLineKind.ACTION && line.kind != IrcLineKind.NOTICE) continue
                    val sender = line.sender ?: continue
                    if (isIgnored(sender)) break
                    out[contactKey(client.settings.networkId, buffer.name)] = DirChatLine(
                        text = IrcFormatting.strip(line.text),
                        fromMe = sender.equals(client.nick, ignoreCase = true),
                        t = line.time.toEpochMilli(),
                    )
                    break
                }
            }
        }
        return out
    }

    private fun applyMonitorToClients() {
        val friends = _friends.value
        for (client in observed) {
            val nicks = friends.filter { it.networkId == client.settings.networkId }.map { it.nick }.toSet()
            client.setMonitored(nicks)
        }
    }

    private fun onPresenceChanged(client: IrcClient) {
        val networkId = client.settings.networkId
        for (friend in _friends.value) {
            if (friend.networkId != networkId) continue
            val key = contactKey(networkId, friend.nick)
            val current = client.presence(friend.nick)
            val previous = lastPresence.put(key, current)
            // Online→offline: the sign-off time, monotonic.
            if (previous == true && current == false) {
                val now = clock()
                val at = maxOf(now, friend.lastOnlineAt)
                scope.launch {
                    try {
                        val patched = api.guarded { patchFriend(friend.id, lastOnlineAt = at) }
                        _friends.value = _friends.value.map { if (it.id == friend.id) patched else it }
                    } catch (e: FriendException) {
                        // The next transition or load reconverges.
                    }
                }
            }
            // A known member/account-tag account backfills an empty friend account, once per friend.
            if (friend.account.isEmpty() && !patchedAccounts.contains(friend.id)) {
                val known = client.buffers.asSequence()
                    .filter { it.kind == IrcBufferKind.CHANNEL }
                    .mapNotNull { buffer -> buffer.member(friend.nick)?.account?.takeIf { it.isNotEmpty() } }
                    .firstOrNull()
                if (!known.isNullOrEmpty()) {
                    patchedAccounts.add(friend.id)
                    scope.launch {
                        try {
                            val patched = api.guarded { patchFriend(friend.id, account = known) }
                            _friends.value = _friends.value.map { if (it.id == friend.id) patched else it }
                        } catch (e: FriendException) {
                            // The next transition or load reconverges.
                        }
                    }
                }
            }
        }
    }
}


