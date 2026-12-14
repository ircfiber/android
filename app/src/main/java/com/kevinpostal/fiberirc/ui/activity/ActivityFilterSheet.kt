package com.kevinpostal.fiberirc.ui.activity

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.R
import com.kevinpostal.fiberirc.data.activity.ActivityFilter
import com.kevinpostal.fiberirc.data.activity.ChannelFacet
import com.kevinpostal.fiberirc.data.activity.MentionRow
import com.kevinpostal.fiberirc.data.activity.PersonFacet
import com.kevinpostal.fiberirc.data.activity.WordFacet
import com.kevinpostal.fiberirc.data.activity.filterMentions
import com.kevinpostal.fiberirc.data.activity.sameActivityFilter
import com.kevinpostal.fiberirc.data.api.PolicyHighlightWord
import com.kevinpostal.fiberirc.data.prefs.AccountStores
import com.kevinpostal.fiberirc.ui.chat.LetterAvatar
import com.kevinpostal.fiberirc.ui.people.badgeText
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Max watch-word length, like the web add box (`maxlength=64`). */
private const val MAX_WORD_CHARS = 64

/**
 * The Activity filter sheet (ports `ActivitySidebar`): Views with counts, Where with a 24 h heat
 * sparkline, Who (top 8), and Watch words with add. Tapping the active filter resets to All.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ActivityFilterSheet(
    active: ActivityFilter,
    rows: List<MentionRow>,
    facets: Triple<List<ChannelFacet>, List<PersonFacet>, List<WordFacet>>,
    unreadCount: Int,
    words: List<String>,
    meNicks: Map<String, String>,
    networkNames: Map<String, String>,
    stores: AccountStores,
    onPick: (ActivityFilter) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = LocalFiberIrcColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val me: (String) -> String = remember(meNicks) { { meNicks[it] ?: "" } }
    val meCount = remember(rows, words) { filterMentions(rows, ActivityFilter.Me, words, me).size }
    val wordsCount = remember(rows, words) { filterMentions(rows, ActivityFilter.Words, words, me).size }
    val multiNet = remember(networkNames) { networkNames.values.toSet().size > 1 }
    val maxHeat = remember(facets) { facets.first.flatMap { it.heat }.maxOrNull()?.coerceAtLeast(1) ?: 1 }
    var adding by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    var addError by remember { mutableStateOf<String?>(null) }

    fun pick(filter: ActivityFilter) {
        onPick(if (filter != ActivityFilter.All && sameActivityFilter(active, filter)) ActivityFilter.All else filter)
    }

    fun save(list: List<String>) {
        scope.launch {
            try {
                val policyWords = stores.notificationPolicy.view.value?.policy?.highlight?.words
                if (policyWords == null) {
                    stores.accountSettings.setHighlightWords(list)
                } else {
                    stores.notificationPolicy.setHighlightWords(
                        list.map { w ->
                            PolicyHighlightWord(
                                w,
                                policyWords.firstOrNull { it.w.equals(w, ignoreCase = true) }?.urgent ?: false,
                            )
                        },
                    )
                }
                addError = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                addError = e.message ?: context.getString(R.string.activity_save_failed)
            }
        }
    }

    fun submitWord() {
        val word = draft.trim()
        if (word.isEmpty()) {
            adding = false
            return
        }
        if (word.length > MAX_WORD_CHARS) {
            addError = context.getString(R.string.activity_word_too_long)
            return
        }
        if (words.any { it.equals(word, ignoreCase = true) }) {
            addError = context.getString(R.string.activity_word_duplicate, word)
            return
        }
        save(words + word)
        draft = ""
        adding = false
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        modifier = modifier,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = Grid.margin).padding(bottom = 24.dp),
        ) {
            SheetSection(stringResource(R.string.activity_filter))
            FilterRow(
                label = stringResource(R.string.activity_all),
                count = if (unreadCount > 0) null else rows.size,
                badge = if (unreadCount > 0) unreadCount else null,
                active = active == ActivityFilter.All,
                onClick = { pick(ActivityFilter.All) },
            )
            FilterRow(
                label = stringResource(R.string.activity_me),
                count = meCount,
                active = active == ActivityFilter.Me,
                onClick = { pick(ActivityFilter.Me) },
            )
            FilterRow(
                label = stringResource(R.string.activity_words),
                count = wordsCount,
                active = active == ActivityFilter.Words,
                onClick = { pick(ActivityFilter.Words) },
            )
            if (facets.first.isNotEmpty()) {
                SheetSection(stringResource(R.string.activity_where))
                for (channel in facets.first) {
                    val channelFilter = ActivityFilter.Channel(channel.key)
                    Row(
                        Modifier.fillMaxWidth()
                            .background(if (sameActivityFilter(active, channelFilter)) c.rowHighlight else c.background)
                            .clickable { pick(channelFilter) }
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            channel.buffer,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (sameActivityFilter(active, channelFilter)) FontWeight.Bold else null,
                            color = c.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (multiNet) {
                            val net = networkNames[channel.key.substringBefore(':')]
                            if (net != null) {
                                Spacer(Modifier.width(6.dp))
                                Text(net, style = MaterialTheme.typography.labelSmall, color = c.textSecondary)
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        Row(verticalAlignment = Alignment.Bottom) {
                            for ((index, n) in channel.heat.withIndex()) {
                                Box(
                                    Modifier.width(3.dp)
                                        .height(if (n == 0) 1.dp else (3 + (n * 9f / maxHeat).toInt()).dp)
                                        .background(c.textSecondary),
                                )
                                if (index < channel.heat.size - 1) Spacer(Modifier.width(1.dp))
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        if (channel.unread > 0) {
                            CountBadge(channel.unread)
                        } else {
                            Text(
                                channel.count.toString(),
                                style = MaterialTheme.typography.labelMedium,
                                color = c.textSecondary,
                            )
                        }
                    }
                }
            }
            if (facets.second.isNotEmpty()) {
                SheetSection(stringResource(R.string.activity_who))
                for (person in facets.second) {
                    val whoFilter = ActivityFilter.Who(person.nick)
                    Row(
                        Modifier.fillMaxWidth()
                            .background(if (sameActivityFilter(active, whoFilter)) c.rowHighlight else c.background)
                            .clickable { pick(whoFilter) }
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LetterAvatar(nick = person.nick, size = 24.dp)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            person.nick,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (sameActivityFilter(active, whoFilter)) FontWeight.Bold else null,
                            color = c.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            person.count.toString(),
                            style = MaterialTheme.typography.labelMedium,
                            color = c.textSecondary,
                        )
                    }
                }
            }
            SheetSection(stringResource(R.string.activity_watch_words))
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (facet in facets.third) {
                    val wordFilter = ActivityFilter.Word(facet.word)
                    FilterChip(
                        selected = sameActivityFilter(active, wordFilter),
                        onClick = { pick(wordFilter) },
                        label = { Text("${facet.word} ${facet.count}") },
                    )
                }
                if (!adding) {
                    FilterChip(
                        selected = false,
                        onClick = { adding = true },
                        label = { Text("＋ ${stringResource(R.string.activity_add)}") },
                    )
                }
            }
            if (adding) {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it; addError = null },
                        label = { Text(stringResource(R.string.activity_add_word_label)) },
                        singleLine = true,
                        isError = addError != null,
                        supportingText = addError?.let { { Text(it) } },
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { adding = false; draft = ""; addError = null }) {
                        Icon(Icons.Filled.Close, contentDescription = null)
                    }
                    TextButton(onClick = ::submitWord) {
                        Text(stringResource(R.string.activity_add))
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun SheetSection(label: String) {
    val c = LocalFiberIrcColors.current
    Text(
        label.uppercase(),
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Bold,
        color = c.textSecondary,
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp),
    )
}

@Composable
private fun FilterRow(
    label: String,
    count: Int?,
    badge: Int? = null,
    active: Boolean,
    onClick: () -> Unit,
) {
    val c = LocalFiberIrcColors.current
    Row(
        Modifier.fillMaxWidth()
            .background(if (active) c.rowHighlight else c.background)
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (active) FontWeight.Bold else null,
            color = c.textPrimary,
            modifier = Modifier.weight(1f),
        )
        if (badge != null && badge > 0) {
            CountBadge(badge)
        } else if (count != null) {
            Text(count.toString(), style = MaterialTheme.typography.labelMedium, color = c.textSecondary)
        }
    }
}

@Composable
private fun CountBadge(count: Int) {
    val c = LocalFiberIrcColors.current
    Box(
        Modifier.background(c.badge, CircleShape).padding(horizontal = 6.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            badgeText(count),
            style = MaterialTheme.typography.labelSmall,
            color = c.badgeText,
        )
    }
}
