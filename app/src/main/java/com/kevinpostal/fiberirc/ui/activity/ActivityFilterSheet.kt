package com.kevinpostal.fiberirc.ui.activity

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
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
import com.kevinpostal.fiberirc.ui.components.AlertDialog
import com.kevinpostal.fiberirc.ui.components.AlertMessage
import com.kevinpostal.fiberirc.ui.components.NavBar
import com.kevinpostal.fiberirc.ui.components.NavDoneButton
import com.kevinpostal.fiberirc.ui.components.OutlinedTextField
import com.kevinpostal.fiberirc.ui.components.PageSheet
import com.kevinpostal.fiberirc.ui.components.TextButton
import com.kevinpostal.fiberirc.ui.people.badgeText
import com.kevinpostal.fiberirc.ui.settings.SettingsRow
import com.kevinpostal.fiberirc.ui.settings.settingsSection
import com.kevinpostal.fiberirc.ui.theme.Brand
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Max watch-word length, like the web add box (`maxlength=64`). */
private const val MAX_WORD_CHARS = 64

/**
 * The Activity filter sheet (ports iOS `ActivityFilterViewController`): a `NavBar` with Done in a
 * `PageSheet`, then inset grouped cards for Views (with counts), Where (with a 24 h heat sparkline),
 * Who (avatars kept clear of the names), and Watch words with add. Tapping the active filter
 * resets to All.
 */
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
    val meCount = remember(rows, words, me) { filterMentions(rows, ActivityFilter.Me, words, me).size }
    val wordsCount = remember(rows, words, me) { filterMentions(rows, ActivityFilter.Words, words, me).size }
    val maxHeat = remember(facets.first) { facets.first.maxOfOrNull { it.heat.maxOrNull() ?: 0 }?.coerceAtLeast(1) ?: 1 }
    val channelCounts = remember(facets.first) { facets.first.groupingBy { it.buffer.lowercase() }.eachCount() }
    var adding by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    var addError by remember { mutableStateOf<String?>(null) }

    fun pick(filter: ActivityFilter) {
        onPick(if (filter != ActivityFilter.All && sameActivityFilter(active, filter)) ActivityFilter.All else filter)
    }

    fun closeAdd() {
        adding = false
        draft = ""
        addError = null
    }

    fun submitWord() {
        val word = draft.trim()
        when {
            word.isEmpty() -> return closeAdd()
            word.length > MAX_WORD_CHARS -> addError = context.getString(R.string.activity_word_too_long)
            words.any { it.equals(word, ignoreCase = true) } -> addError = context.getString(R.string.activity_word_duplicate, word)
            else -> scope.launch {
                try {
                    val policyWords = stores.notificationPolicy.view.value?.policy?.highlight?.words
                    if (policyWords == null) {
                        stores.accountSettings.setHighlightWords(words + word)
                    } else {
                        stores.notificationPolicy.setHighlightWords(policyWords + PolicyHighlightWord(word, false))
                    }
                    closeAdd()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    addError = e.message ?: context.getString(R.string.activity_save_failed)
                }
            }
        }
    }

    PageSheet(onDismiss = onDismiss) {
        Column(Modifier.fillMaxSize().background(c.groupedBackground)) {
            NavBar(
                title = stringResource(R.string.activity_filter),
                trailing = { NavDoneButton(onClick = onDismiss) },
            )
            val where = stringResource(R.string.activity_where)
            val who = stringResource(R.string.activity_who)
            val watchWords = stringResource(R.string.activity_watch_words)
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(start = Grid.margin, end = Grid.margin, bottom = Grid.section),
            ) {
                settingsSection(
                    key = "views",
                    rows = listOf(
                        {
                            FilterPickRow(
                                title = stringResource(R.string.activity_all),
                                count = unreadCount.takeIf { it > 0 }?.let(::badgeText),
                                active = active == ActivityFilter.All,
                                onClick = { pick(ActivityFilter.All) },
                            )
                        },
                        {
                            FilterPickRow(
                                title = stringResource(R.string.activity_me),
                                count = meCount.takeIf { it > 0 }?.toString(),
                                active = active == ActivityFilter.Me,
                                onClick = { pick(ActivityFilter.Me) },
                            )
                        },
                        {
                            FilterPickRow(
                                title = stringResource(R.string.activity_words),
                                count = wordsCount.takeIf { it > 0 }?.toString(),
                                active = active == ActivityFilter.Words,
                                onClick = { pick(ActivityFilter.Words) },
                            )
                        },
                    ),
                )
                if (facets.first.isNotEmpty()) {
                    settingsSection(
                        key = "where",
                        header = where,
                        rows = facets.first.map<_, @Composable () -> Unit> { channel ->
                            {
                                ChannelPickRow(
                                    channel = channel,
                                    network = if (channelCounts.getValue(channel.buffer.lowercase()) > 1) {
                                        networkNames[channel.key.substringBefore(':')]
                                    } else null,
                                    maxHeat = maxHeat,
                                    active = sameActivityFilter(active, ActivityFilter.Channel(channel.key)),
                                    onClick = { pick(ActivityFilter.Channel(channel.key)) },
                                )
                            }
                        },
                    )
                }
                if (facets.second.isNotEmpty()) {
                    settingsSection(
                        key = "who",
                        header = who,
                        rows = facets.second.map<_, @Composable () -> Unit> { person ->
                            {
                                val filter = ActivityFilter.Who(person.nick)
                                SettingsRow(
                                    title = person.nick,
                                    value = person.count.toString(),
                                    leading = {
                                        LetterAvatar(person.nick, 20.dp, shape = CircleShape)
                                    },
                                    trailing = checkmark(sameActivityFilter(active, filter)),
                                    onClick = { pick(filter) },
                                )
                            }
                        },
                    )
                }
                settingsSection(
                    key = "words",
                    header = watchWords,
                    rows = facets.third.map<_, @Composable () -> Unit> { facet ->
                        {
                            val word = ActivityFilter.Word(facet.word)
                            SettingsRow(
                                title = facet.word,
                                value = facet.count.toString(),
                                trailing = checkmark(sameActivityFilter(active, word)),
                                onClick = { pick(word) },
                            )
                        }
                    } + listOf(
                        {
                            SettingsRow(
                                title = "＋ ${stringResource(R.string.activity_add)}",
                                titleColor = c.link,
                                onClick = { adding = true },
                            )
                        },
                    ),
                )
            }
        }
    }

    if (adding) {
        AlertDialog(
            onDismissRequest = ::closeAdd,
            title = { Text(stringResource(R.string.activity_add_word_label)) },
            text = {
                addError?.let { AlertMessage(it, color = c.error) }
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it; addError = null },
                    singleLine = true,
                    isError = addError != null,
                    keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submitWord() }),
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = { TextButton(onClick = ::submitWord) { Text(stringResource(R.string.activity_add_word_action)) } },
            dismissButton = { TextButton(onClick = ::closeAdd) { Text(stringResource(R.string.people_cancel)) } },
        )
    }
}

/** A Views row: title with the count below it and a checkmark when active. */
@Composable
private fun FilterPickRow(title: String, count: String?, active: Boolean, onClick: () -> Unit) =
    SettingsRow(title, subtitle = count, onClick = onClick, trailing = checkmark(active))

private fun checkmark(active: Boolean): (@Composable () -> Unit)? = if (!active) null else {
    { Icon(Icons.Rounded.Check, contentDescription = null, tint = LocalFiberIrcColors.current.link) }
}

/**
 * A Where row: the channel, its unread (amber) or total count, and its 24 h heat bars, scaled to [maxHeat], or the
 * checkmark. [network] tells two channels of one name apart.
 */
@Composable
private fun ChannelPickRow(channel: ChannelFacet, network: String?, maxHeat: Int, active: Boolean, onClick: () -> Unit) {
    val c = LocalFiberIrcColors.current
    SettingsRow(
        title = channel.buffer,
        subtitle = network,
        value = (if (channel.unread > 0) channel.unread else channel.count).toString(),
        valueColor = if (channel.unread > 0) Brand.amber else null,
        onClick = onClick,
        trailing = checkmark(active) ?: if (channel.heat.all { it == 0 }) null else {
            {
                Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                    for (n in channel.heat) {
                        Box(
                            Modifier.width(4.dp)
                                .height(if (n == 0) 1.dp else (3 + (n * 9f / maxHeat).toInt()).dp)
                                .background(c.textTertiary, RoundedCornerShape(1.dp)),
                        )
                    }
                }
            }
        },
    )
}
