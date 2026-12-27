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

private fun JsonObject.writableFlags() = rows("flagDefinitions").filter {
    val letter = it.str("flag").singleOrNull()
    letter != null && letter.isLetter() && (str("provider") != "atheme" || letter !in "Fb")
}

private fun JsonObject.restorable(grant: Grant): Boolean = when (grant.provider) {
    "xop" -> grant.value in tiers.values && grant.value in strings("xopTiers")
    "access" -> grant.value.toIntOrNull()?.let { it != 0 && it in -9999..10000 } == true
    "flags" -> grant.value.removePrefix("+").let { letters ->
        letters.isNotEmpty() && letters.all { c -> rows("flagDefinitions").any { it.str("flag") == c.toString() } }
    }
    else -> false
}

private fun JsonObject.templates(): List<JsonObject> {
    val writable = writableFlags().mapNotNull { it.str("flag").singleOrNull() }.toSet()
    return rows("roles").filter { template ->
        val letters = template.str("flags").removePrefix("+")
        template.flag("grantable") && template.str("name").isNotBlank() && letters.isNotEmpty() &&
            letters.all { it != 'F' && it in writable }
    }
}

/** A service check at dispatch is not positive authority for a multi-account FLAGS change. */
private fun ServiceView.checkBatch(subjects: List<Subject>) {
    if (subjects.size < 2) return
    for (subject in subjects) {
        if (subject.after == null) ensureServices(subject.before?.let { data.restorable(it) } == true,
            "Review non-restorable access entries individually.")
    }
    if (subjects.none { it.after?.provider == "flags" }) return
    ensureServices(response.obj("capabilities").obj("channelAccessSet").str("state") == "allowed" &&
        data.obj("providerCapabilities").obj("flags").str("state") == "allowed",
        "Batch flag changes require explicit authority. Review each account separately.")
    val choices = data.templates().map { it.str("flags").removePrefix("+").toSet() }
    val proven = choices.flatten().toSet()
    for (subject in subjects) {
        val prior = subject.before?.value.orEmpty().removePrefix("+")
        ensureServices((subject.before == null || subject.before.provider == "flags") &&
            (data.flag("actorIsFounder") || prior.all { it in proven }) &&
            subject.after != null && subject.after.value.removePrefix("+").toSet() in choices,
            "Choose an authorized role template or review these accounts individually.")
    }
}

private fun JsonObject.propose(subject: Subject, role: String, custom: String): Grant? {
    if (role == "none") {
        ensureServices(subject.before != null, "There is no grant to remove for ${subject.account}.")
        return null
    }
    if (role in tiers && subject.before != null) ensureServices(restorable(subject.before),
        "This entry cannot be restored as listed. Review it individually.")
    ensureServices(str("provider") != "atheme" || 'b' !in subject.before?.value.orEmpty(),
        "This grant includes an auto-kick. Review it separately.")
    val available = subject.before?.let { listOf(it.provider) } ?: listOf("xop", "access", "flags")
    for (provider in available) {
        if (provider !in strings("providers") || !Change.channelAccessSet.permits(obj("providerCapabilities").obj(provider).str("state"))) continue
        val value = when (provider) {
            "xop" -> tiers[role]?.takeIf { it in strings("xopTiers") }
            "access" -> if (role != "level") level(role) else custom.takeIf { v ->
                val n = v.toIntOrNull(); n != null && n in -9999..10000 && n != 0 && n.toString() == v
            }
            else -> {
                val allowed = writableFlags().map { it.str("flag").single() }
                val preserved = subject.before?.value.orEmpty().filter { it.isLetter() && it !in allowed }
                custom.removePrefix("+").takeIf { v -> role == "flags" && v.isNotEmpty() &&
                    v.all { it in allowed } && v.toSet().size == v.length }?.let { "+$it$preserved" }
            }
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
    var group by remember { mutableStateOf<String?>(null) }
    group?.let { selected ->
        ServiceDialog(api, client, "group", target = selected, onDismiss = { group = null; refresh++ })
        return
    }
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
                        fresh.checkBatch(r.subjects)
                        val (change, params) = subject.parameters(fresh)
                        val result = session.submit(fresh, change, params)
                        expected = result.str("revision")
                        receipts.add("Confirmed ${subject.account}: ${subject.after?.value ?: "removed"}.")
                        if (r.subjects.size == 1 && (subject.after != null || subject.nick != null) &&
                            (subject.before == null || fresh.data.restorable(subject.before))) {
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
                    val atheme = loaded.data.str("provider") == "atheme"
                    if (atheme) {
                        val own = loaded.data.strings("actorGroups").filter(::isServiceGroup)
                        if (own.isNotEmpty()) Text("Your groups: ${own.joinToString()}")
                    }
                    OutlinedTextField(search, { search = it; count = 30 }, label = { Text("Filter or add by live nick") }, singleLine = true)
                    if (search.isNotBlank()) choose("Verify ${search.trim()}") { targets = listOf(search.trim()); account = ""; refresh++ }()
                    val rows = loaded.data.rows("entries").filter { it.str("account").contains(search, true) || it.str("mask").contains(search, true) }
                    for (row in rows.take(count)) {
                        val who = row.str("account")
                        val mask = row.str("mask")
                        if (who.isEmpty() && atheme && row.str("provider") == "flags" && isServiceGroup(mask)) {
                            if (client.services?.trusted("groupserv") != null) {
                                choose("GroupServ · $mask · ${row.str("value")}") {
                                    if (loaded.current()) group = mask else status = "Refresh the access list first."
                                }()
                            } else Text("$mask · Approve GroupServ in Settings → Services for group details.")
                        } else if (who.isEmpty()) Text("$mask · mask only") else choose("$who · ${row.str("value")}") {
                            targets = emptyList(); account = who; refresh++
                        }()
                    }
                    if (rows.size > count) choose("Show more") { count += 30 }()
                }
                loaded != null -> {
                    for (s in subjects) Text("${s.account}: ${s.before?.value ?: "no saved role"}")
                    val flagsOnly = loaded.data.strings("providers") == listOf("flags")
                    if (!flagsOnly) for (r in tiers.keys) choose(r, role == r) { role = r }()
                    if (subjects.all { it.before != null } && loaded.allows(Change.channelAccessRemove))
                        choose("Remove access", role == "none") { role = "none" }()
                    val flags = loaded.data.writableFlags()
                    for ((key, label) in mapOf("access" to "level", "flags" to "flags")) if (key in loaded.data.strings("providers")) {
                        if (!loaded.allows(Change.channelAccessSet) ||
                            !Change.channelAccessSet.permits(loaded.data.obj("providerCapabilities").obj(key).str("state"))) {
                            Text("Changing $label is not authorized.")
                            continue
                        }
                        if (key == "flags" && subjects.size > 1) {
                            Text("Choose an authorized role template. Custom flags are available one account at a time.")
                            continue
                        }
                        choose("Custom $label", role == label) {
                            role = label
                            custom = if (label == "flags") subjects.singleOrNull()?.before?.value.orEmpty()
                                .filter { c -> flags.any { it.str("flag") == c.toString() } } else ""
                        }()
                        if (role == label && label == "flags") {
                            for (definition in flags) {
                                val letter = definition.str("flag")
                                choose("$letter · ${definition.str("description")}", letter in custom) {
                                    custom = if (letter in custom) custom.replace(letter, "") else custom + letter
                                }()
                            }
                        } else if (role == label) OutlinedTextField(custom, { custom = it }, label = { Text("New $label") }, singleLine = true)
                    }
                    if (loaded.allows(Change.channelAccessSet) &&
                        Change.channelAccessSet.permits(loaded.data.obj("providerCapabilities").obj("flags").str("state"))) {
                        for (template in loaded.data.templates()) {
                            val letters = template.str("flags").removePrefix("+")
                            choose(template.str("name"), role == "flags" && custom == letters) { role = "flags"; custom = letters }()
                        }
                    }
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
                val proposals = subjects.map { s -> s.copy(after = loaded.data.propose(s, role, custom)) }
                loaded.checkBatch(proposals)
                val changes = proposals.filterNot { s ->
                    s.before == s.after || (s.before?.provider == "flags" && s.after?.provider == "flags" &&
                        s.before.value.removePrefix("+").toSet() == s.after.value.removePrefix("+").toSet())
                }
                ensureServices(changes.isNotEmpty(), "All selected accounts already have this access.")
                changes.forEach { it.parameters(loaded) }
                review = AccessReview(loaded, changes); status = ""
            } catch (e: ServiceFailure) { status = e.message.orEmpty() }
        }) { Text("Review") } else if (!busy) TextButton(onClick = { undo = null; refresh++ }) { Text("Refresh") }
    }, dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text("Close") } })
}
