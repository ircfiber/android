package com.kevinpostal.fiberirc.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.ui.components.AlertDialog
import com.kevinpostal.fiberirc.ui.components.NavButton
import com.kevinpostal.fiberirc.ui.components.OutlinedTextField
import com.kevinpostal.fiberirc.ui.components.TextButton
import com.kevinpostal.fiberirc.ui.theme.Brand
import com.kevinpostal.fiberirc.ui.theme.Corners
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kevinpostal.fiberirc.data.api.PolicyHighlightWord
import com.kevinpostal.fiberirc.data.prefs.AccountSettingsStore
import com.kevinpostal.fiberirc.data.prefs.NotificationPolicyStore
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private const val MAX_WORDS = 100
private const val MAX_WORD_BYTES = 64

/**
 * The server's rules (trimmed, ≤64 UTF-8 bytes, unique ignoring case, ≤100 words), checked up front so the user
 * gets a reason instead of a silently normalized list. Null = [word] may be added.
 */
internal fun highlightWordProblem(word: String, words: List<String>): String? = when {
    word.toByteArray(Charsets.UTF_8).size > MAX_WORD_BYTES -> "Highlight words can be at most 64 bytes."
    words.any { it.equals(word, ignoreCase = true) } -> "“$word” is already a highlight word."
    words.size >= MAX_WORDS -> "You can have at most 100 highlight words."
    else -> null
}

/**
 * Settings → Highlight Words (ports `HighlightWordsViewController`): words that highlight a message like a
 * mention of your nick, kept on the account and shared with the web. Add (+), delete per row (swipe or ✕). With a
 * notification policy (v2 servers) the words are the policy's: each row has an urgent star (urgent words break
 * through quiet hours) and every change saves through [NotificationPolicyStore.setHighlightWords]; otherwise the
 * whole list saves through [AccountSettingsStore.setHighlightWords] (POST /api/me/highlight-words).
 */
@Composable
fun HighlightWordsScreen(accountSettings: AccountSettingsStore, notificationPolicy: NotificationPolicyStore, onBack: () -> Unit) {
    val c = LocalFiberIrcColors.current
    val scope = rememberCoroutineScope()
    val alerts = rememberAlertState()
    val accountWords by accountSettings.highlightWords.collectAsStateWithLifecycle()
    val policyView by notificationPolicy.view.collectAsStateWithLifecycle()
    val policyWords = policyView?.policy?.highlight?.words
    val words = policyWords?.map { it.w } ?: accountWords
    var adding by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }

    fun perform(action: suspend () -> Unit) {
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                alerts.show("Couldn't save highlight words", e)
            }
        }
    }

    fun save(list: List<String>) {
        if (policyWords == null) return perform { accountSettings.setHighlightWords(list) }
        // A word keeps its star while it stays in the list.
        val next = list.map { w -> PolicyHighlightWord(w, policyWords.firstOrNull { it.w.equals(w, ignoreCase = true) }?.urgent ?: false) }
        perform { notificationPolicy.setHighlightWords(next) }
    }

    fun add(raw: String) {
        val word = raw.trim()
        if (word.isEmpty()) return
        highlightWordProblem(word, words)?.let { alerts.show("Add Highlight Word", it); return }
        save(words + word)
    }

    SettingsScaffold(
        title = "Highlight Words",
        onBack = onBack,
        actions = {
            NavButton(Icons.Filled.Add, "Add Highlight Word", onClick = { draft = ""; adding = true })
        },
    ) {
        policyView?.policy?.highlight?.let { highlight ->
            item(key = "highlight-matching") {
                HighlightSettings(highlight) { change -> perform { notificationPolicy.patchPolicy(change) } }
            }
        }
        if (words.isEmpty()) item { Text("No custom highlight words set. Your nickname is highlighted by default.") }
        if (words.isNotEmpty()) {
            settingsSection(
                key = "words",
                footer = if (policyWords != null) {
                    "Messages containing these words are highlighted like mentions of your nick. Swipe a word to mark " +
                        "it urgent (★): urgent words break through quiet hours. Saved to your account and used on the " +
                        "web too."
                } else {
                    "Messages containing these words are highlighted like mentions of your nick. Saved to your account " +
                        "and used on the web too."
                },
                rows = words.map { word ->
                    {
                        val urgent = policyWords?.firstOrNull { it.w == word }?.urgent
                        SwipeActionRow("Delete", c.error, onSwipe = { save(words.filter { it != word }) }) {
                            SettingsRow(
                                word,
                                leading = if (urgent == null) null else ({
                                    Box(
                                        Modifier.clip(Corners.capsule)
                                            .clickable(
                                                role = Role.Button,
                                                onClick = { perform { notificationPolicy.toggleUrgent(word) } },
                                            )
                                            .semantics {
                                                contentDescription = if (urgent) "Urgent: $word" else "Not urgent: $word"
                                            }
                                            .padding(10.dp).size(24.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            if (urgent) Icons.Filled.Star else Icons.Outlined.StarOutline,
                                            contentDescription = null,
                                            tint = if (urgent) Brand.amber else c.textSecondary,
                                        )
                                    }
                                }),
                            )
                        }
                    }
                },
            )
        }
    }

    if (adding) {
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text("Add Highlight Word") },
            text = {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.None,
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { adding = false; add(draft) }),
                )
            },
            dismissButton = { TextButton(onClick = { adding = false }) { Text("Cancel") } },
            confirmButton = { TextButton(onClick = { adding = false; add(draft) }) { Text("Add") } },
        )
    }
    ErrorDialog(alerts)
}
