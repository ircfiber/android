package com.kevinpostal.fiberirc.ui.actions

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.kevinpostal.fiberirc.data.api.*
import com.kevinpostal.fiberirc.data.irc.IrcBuffer
import com.kevinpostal.fiberirc.data.irc.IrcClient
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.*

private val tiers = linkedMapOf("manager" to "SOP", "op" to "AOP", "halfop" to "HOP", "voice" to "VOP")
private val privileges = listOf("ACCESS_CHANGE", "AUTOOP", "AUTOHALFOP", "AUTOVOICE")
private data class Grant(val provider: String, val value: String)
private data class Subject(val nick: String?, val account: String, val before: Grant?, val after: Grant? = null)
private data class AccessReview(val view: ServiceView, val subjects: List<Subject>)

private fun JsonObject.level(role: String): String? {
    val index = tiers.keys.indexOf(role)
    if (index < 0) return null
    fun levelOf(key: String) = rows("levels").singleOrNull { it.str("privilege") == key }?.str("level")?.toIntOrNull()?.takeIf { it in 1..10000 }
    var level = levelOf(privileges[index]) ?: return null
    if (index == 0) level = maxOf(level, levelOf("AUTOPROTECT") ?: 0)
    val higher = privileges.take(index) + listOf("AUTOOWNER", "FOUNDER") + if (index > 0) listOf("AUTOPROTECT") else emptyList()
    return level.toString().takeUnless { higher.any { (levelOf(it) ?: Int.MAX_VALUE) <= level } }
}

private fun JsonObject.grant(account: String, actor: String): Grant? {
    ensureServices(flag("registered") && flag("complete") && this["entries"] is JsonArray, "Access list incomplete or channel unregistered.")
    val matches = rows("entries").filter { it.str("account").equals(account, true) }
    ensureServices(matches.size <= 1, "Several entries match $account. Cannot safely change access.")
    val entry = matches.singleOrNull()
    ensureServices(!str("founder").equals(account, true) && !(flag("actorIsFounder") && actor.equals(account, true)) &&
        !(str("provider") == "atheme" && 'F' in entry?.str("value").orEmpty()), "Founder access is read-only.")
    if (entry == null) return null
    val provider = entry.str("provider")
    ensureServices(provider in strings("providers") && provider in setOf("access", "xop", "flags"), "Unknown access provider.")
    return Grant(provider, entry.str("value"))
}

private fun JsonObject.propose(subject: Subject, role: String, custom: String): Grant? {
    if (role == "none") {
        ensureServices(subject.before != null, "There is no grant to remove for ${subject.account}.")
        return null
    }
    val available = subject.before?.let { listOf(it.provider) } ?: listOf("xop", "access", "flags")
    for (provider in available) {
        if (provider !in strings("providers") || !Change.channelAccessSet.permits(obj("providerCapabilities").obj(provider).str("state"))) continue
        val value = when (provider) {
            "xop" -> tiers[role]?.takeIf { it in strings("xopTiers") }
            "access" -> if (role != "level") level(role) else custom.takeIf { v ->
                val n = v.toIntOrNull(); n != null && n in -9999..10000 && n != 0 && n.toString() == v
            }
            else -> custom.removePrefix("+").takeIf { v -> role == "flags" && v.isNotEmpty() &&
                v.all { c -> rows("flagDefinitions").any { it.str("flag") == c.toString() } } }?.let { "+$it" }
        }
        if (value != null) return Grant(provider, value)
    }
    throw ServiceFailure("That role or value is not available for ${subject.account}.")
}

private fun Subject.parameters(view: ServiceView): Pair<Change, JsonObject> {
    val change = if (after == null) Change.channelAccessRemove else Change.channelAccessSet
    val provider = (after ?: before)?.provider ?: throw ServiceFailure("No access change.")
    val resign = after == null && view.data.str("provider") == "atheme" && account.equals(view.session.actor, true)
    ensureServices(view.allows(change) && (resign || change.permits(view.data.obj("providerCapabilities").obj(provider).str("state"))),
        "Services did not authorize this access change.")
    val value = when {
        after == null -> before?.value?.takeIf { provider == "xop" && it in tiers.values }
        provider != "flags" -> after.value
        else -> {
            val from = before?.value.orEmpty().filter(Char::isLetter).toSet()
            val to = after.value.filter(Char::isLetter).toSet()
            fun signed(sign: String, chars: Set<Char>) = if (chars.isEmpty()) "" else sign + chars.joinToString("")
            signed("+", to - from) + signed("-", from - to)
        }
    }
    ensureServices(before != after && value != "", "No change for $account.")
    return change to fields("channel" to view.scope.str("channel"), "account" to account, "targetNick" to nick,
        "provider" to provider, "value" to value)
}

@Composable
internal fun SavedAccess(
    api: SiteApi, client: IrcClient, channel: IrcBuffer, targetNicks: List<String>, action: String, remove: Boolean,
    onDismiss: () -> Unit,
) = AccessEditor(api, client, channel.name, channel, targetNicks, action, remove, onDismiss)

@Composable
internal fun RecordedAccess(api: SiteApi, client: IrcClient, name: String, onDismiss: () -> Unit) =
    AccessEditor(api, client, name, null, emptyList(), "access", false, onDismiss)

@Composable
private fun AccessEditor(
    api: SiteApi, client: IrcClient, name: String, channel: IrcBuffer?, targetNicks: List<String>,
    action: String, remove: Boolean, onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val step = action == "channelUp" || action == "channelDown"
    var refresh by remember { mutableIntStateOf(0) }
    val session = remember(refresh) { ServiceSession(api, client) }
    DisposableEffect(session) { onDispose { session.close() } }
    var targets by remember { mutableStateOf(targetNicks) }
    var account by remember { mutableStateOf("") }
    var search by remember { mutableStateOf("") }
    var role by remember { mutableStateOf(if (remove) "none" else action.takeIf { it in tiers }.orEmpty()) }
    var custom by remember { mutableStateOf("") }
    var count by remember { mutableIntStateOf(30) }
    var undo by remember { mutableStateOf<Subject?>(null) }
    var busy by remember { mutableStateOf(false) }
    var view by remember(session) { mutableStateOf<ServiceView?>(null) }
    var subjects by remember(session) { mutableStateOf(emptyList<Subject>()) }
    var review by remember(session) { mutableStateOf<AccessReview?>(null) }
    var status by remember(session) { mutableStateOf("") }
    val channelParams = fields("channel" to name)
    suspend fun checkChannel() {
        ensureServices(client.services?.trusted("chanserv") != null && (step || client.services?.trusted("nickserv") != null),
            "Approve ChanServ and NickServ in Settings → Services first.")
        if (channel != null) {
            ensureServices(client.activeChannel(channel) && name == channel.name, "Join the channel first.")
        } else {
            val recorded = session.read(Inquiry.accountAlist)
            ensureServices(recorded.data.rows("entries").singleOrNull { it.str("channel").equals(name, true) } != null,
                "This channel is no longer listed for your account. Refresh My channels.")
        }
    }
    suspend fun verify(nick: String): String {
        val member = channel?.member(nick)
        ensureServices(!client.serviceIdentity(nick, member?.host.orEmpty()), "Service identities cannot receive access.")
        val info = session.read(Inquiry.accountInfo, fields("targetNick" to nick)).data
        val found = info.str("targetAccount")
        ensureServices(found.isNotBlank() && !info.flag("service") && (member?.account.isNullOrBlank() ||
            member?.account.equals(found, true)), "Cannot verify the account for $nick.")
        return found
    }
    LaunchedEffect(session) {
        busy = true
        try {
            checkChannel()
            val resolved = if (account.isNotEmpty()) listOf(null to account) else targets.map { it to verify(it) }
            ensureServices(resolved.distinctBy { it.second.lowercase() }.size == resolved.size, "Several names point to the same account.")
            val loaded = session.read(if (step) Inquiry.channelInfo else Inquiry.channelAccessList, channelParams)
            subjects = resolved.map { (nick, who) ->
                val before = loaded.data.grant(who, session.actor)
                ensureServices(nick != null || before != null, "The entry has disappeared.")
                Subject(nick, who, before)
            }
            view = loaded
            if (step) {
                ensureServices(session.actor.isNotEmpty() && loaded.allows(Change.valueOf(action)), "Step up or down not authorized.")
                review = AccessReview(loaded, emptyList())
            }
        } catch (e: ServiceFailure) { status = e.message.orEmpty() } finally { busy = false }
        while (view != null && view?.current() == true) delay(500)
        if (view != null && !busy) { view = null; review = null; status = "Review expired. Refresh to continue." }
    }
    fun apply(r: AccessReview) {
        if (busy || review !== r) return
        review = null; view = null; undo = null; busy = true
        scope.launch {
            val receipts = mutableListOf<String>()
            try {
                checkChannel()
                ensureServices(r.view.current())
                if (step) {
                    session.submit(r.view, Change.valueOf(action), channelParams)
                    receipts.add("Confirmed ${if (action == "channelUp") "step up" else "step down"} in $name.")
                } else {
                    var expected = r.view.revision
                    for (subject in r.subjects) {
                        ensureServices(android.os.SystemClock.elapsedRealtime() < r.view.expires && expected.isNotEmpty())
                        subject.nick?.let { ensureServices(verify(it).equals(subject.account, true)) }
                        checkChannel()
                        val fresh = session.read(Inquiry.channelAccessList, channelParams)
                        ensureServices(android.os.SystemClock.elapsedRealtime() < r.view.expires && fresh.revision == expected &&
                            fresh.data.grant(subject.account, session.actor) == subject.before)
                        if (channel != null) ensureServices(client.activeChannel(channel) && name == channel.name)
                        val (change, params) = subject.parameters(fresh)
                        val result = session.submit(fresh, change, params)
                        expected = result.str("revision")
                        receipts.add("Confirmed ${subject.account}: ${subject.after?.value ?: "removed"}.")
                        if (r.subjects.size == 1 && (subject.after != null || subject.nick != null) &&
                            (subject.before?.provider != "xop" || subject.before.value in tiers.values)) {
                            val after = result.obj("data").takeIf { it.flag("complete") }?.grant(subject.account, session.actor)
                            if (after != null || subject.after == null) undo = subject.copy(before = after, after = subject.before)
                        }
                    }
                }
            } catch (e: ServiceFailure) { receipts.add(e.message.orEmpty()) }
            finally { busy = false; status = receipts.joinToString("\n") }
        }
    }
    fun choose(text: String, selected: Boolean = false, block: () -> Unit): @Composable () -> Unit = {
        TextButton(onClick = block) { Text(if (selected) "Selected: $text" else text) }
    }
    val loaded = view
    val pending = review
    AlertDialog(onDismissRequest = { if (!busy) onDismiss() }, title = { Text("Saved access · $name") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            if (busy) Text("Checking services…")
            if (status.isNotEmpty()) Text(status)
            when {
                pending != null -> {
                    Text("Acting as ${session.actor} on ${client.settings.networkName}.")
                    if (step) Text(if (action == "channelUp") "Step up via ChanServ?" else "Step down via ChanServ?")
                    for (s in pending.subjects) {
                        Text("${s.nick.orEmpty()} · ${s.account}: ${s.before?.value ?: "none"} → ${s.after?.value ?: "remove"}")
                        if (s.account.equals(session.actor, true)) Text("You may lose your own access.")
                    }
                }
                loaded != null && subjects.isEmpty() -> {
                    Text("Founder: ${loaded.data.str("founder").ifEmpty { "unknown" }}. Saved roles persist after leaving.")
                    OutlinedTextField(search, { search = it; count = 30 }, label = { Text("Filter or add by live nick") }, singleLine = true)
                    if (search.isNotBlank()) choose("Verify ${search.trim()}") { targets = listOf(search.trim()); account = ""; refresh++ }()
                    val rows = loaded.data.rows("entries").filter { it.str("account").contains(search, true) || it.str("mask").contains(search, true) }
                    for (row in rows.take(count)) {
                        val who = row.str("account")
                        if (who.isEmpty()) Text("${row.str("mask")} · mask only") else choose("$who · ${row.str("value")}") {
                            targets = emptyList(); account = who; refresh++
                        }()
                    }
                    if (rows.size > count) choose("Show more") { count += 30 }()
                }
                loaded != null -> {
                    for (s in subjects) Text("${s.account}: ${s.before?.value ?: "no saved role"}")
                    for (r in tiers.keys + "none") choose(if (r == "none") "Remove access" else r, role == r) { role = r }()
                    for ((key, label) in mapOf("access" to "level", "flags" to "flags")) if (key in loaded.data.strings("providers")) {
                        choose("Custom $label", role == label) { role = label; custom = "" }()
                        if (role == label) OutlinedTextField(custom, { custom = it }, label = { Text("New $label") }, singleLine = true)
                    }
                    for (template in loaded.data.rows("roles").filter { it.flag("grantable") }) choose(template.str("name")) {
                        role = "flags"; custom = template.str("flags")
                    }()
                }
            }
            undo?.let { inverse -> choose("Undo") {
                undo = null; busy = true
                scope.launch {
                    try {
                        checkChannel()
                        val fresh = session.read(Inquiry.channelAccessList, channelParams)
                        ensureServices(fresh.data.grant(inverse.account, session.actor) == inverse.before)
                        inverse.parameters(fresh)
                        view = fresh; review = AccessReview(fresh, listOf(inverse)); status = "Review undo"
                    } catch (e: ServiceFailure) { status = e.message.orEmpty() } finally { busy = false }
                }
            }() }
        }
    }, confirmButton = {
        if (pending != null) TextButton(onClick = { apply(pending) }) { Text("Confirm") }
        else if (loaded != null && subjects.isNotEmpty()) TextButton(enabled = role.isNotEmpty(), onClick = {
            try {
                ensureServices(loaded.current())
                val changes = subjects.map { s -> s.copy(after = loaded.data.propose(s, role, custom)).also { it.parameters(loaded) } }
                review = AccessReview(loaded, changes); status = ""
            } catch (e: ServiceFailure) { status = e.message.orEmpty() }
        }) { Text("Review") } else if (!busy) TextButton(onClick = { undo = null; refresh++ }) { Text("Refresh") }
    }, dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Close") } })
}
