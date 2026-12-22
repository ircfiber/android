package com.kevinpostal.fiberirc.ui.management

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.kevinpostal.fiberirc.ui.components.AlertDialog
import com.kevinpostal.fiberirc.ui.components.AlertMessage
import com.kevinpostal.fiberirc.ui.components.NavBar
import com.kevinpostal.fiberirc.ui.components.NavCloseButton
import com.kevinpostal.fiberirc.ui.components.NavTextButton
import com.kevinpostal.fiberirc.ui.components.Separator
import com.kevinpostal.fiberirc.ui.components.TextButton
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Reorder Connections… / Reorder Pins… (ports `ReorderViewController`): [items] (id to title) with move handles.
 * Drag a row's handle below the next row to move it. Save hands the ids in their new order to [onSave] and runs
 * [onClose]; a failed save says why and stays open. Cancel keeps the old order.
 *
 * Callers: Reorder Connections → `NetworkLayoutStore.setNetworkOrder`; Reorder Pins → `PinListStore.setOrder` (both
 * throw on a failed save, after reverting).
 */
@Composable
fun ReorderScreen(
    title: String,
    items: List<Pair<String, String>>,
    onSave: suspend (List<String>) -> Unit,
    onClose: () -> Unit,
) {
    val list = remember(items) { items.toMutableStateList() }
    val listState = rememberLazyListState()
    var draggingKey by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val colors = LocalFiberIrcColors.current

    fun onDrag(dy: Float) {
        dragOffset += dy
        val visible = listState.layoutInfo.visibleItemsInfo
        val current = visible.firstOrNull { it.key == draggingKey } ?: return
        val center = current.offset + dragOffset + current.size / 2f
        val target = visible.firstOrNull {
            it.key != draggingKey && center >= it.offset && center < it.offset + it.size
        } ?: return
        list.add(target.index, list.removeAt(current.index))
        // Keep the row under the finger: its new slot is where the target was.
        dragOffset += current.offset - target.offset
    }

    BackHandler(onBack = onClose)
    Column(Modifier.fillMaxSize().background(colors.panelAlt)) {
        NavBar(
            title,
            leading = { NavCloseButton(onClose) },
            trailing = {
                NavTextButton(
                    "Save",
                    {
                        saving = true
                        val ids = list.map { it.first }
                        scope.launch {
                            try {
                                onSave(ids)
                                onClose()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                error = e.message ?: e.toString()
                            } finally {
                                saving = false
                            }
                        }
                    },
                    prominent = true,
                    enabled = !saving,
                )
            },
        )
        LazyColumn(Modifier.fillMaxSize().testTag("reorderList"), state = listState) {
            itemsIndexed(list, key = { _, it -> it.first }) { _, item ->
                val dragging = item.first == draggingKey
                Row(
                    Modifier.fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .background(if (dragging) colors.groupedCell else colors.panelAlt)
                        .zIndex(if (dragging) 1f else 0f)
                        .graphicsLayer { translationY = if (dragging) dragOffset else 0f },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        item.second,
                        color = colors.chatText,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f).padding(start = Grid.margin, end = Grid.gutter, top = Grid.gutter, bottom = Grid.gutter),
                    )
                    Icon(
                        Icons.Filled.DragHandle,
                        contentDescription = "Reorder ${item.second}",
                        tint = colors.textTertiary,
                        modifier = Modifier.padding(end = Grid.margin).pointerInput(item.first) {
                            detectDragGestures(
                                onDragStart = {
                                    draggingKey = item.first
                                    dragOffset = 0f
                                },
                                onDragEnd = { draggingKey = null; dragOffset = 0f },
                                onDragCancel = { draggingKey = null; dragOffset = 0f },
                                onDrag = { change, amount ->
                                    change.consume()
                                    onDrag(amount.y)
                                },
                            )
                        },
                    )
                }
                Separator(start = Grid.margin)
            }
        }
    }

    error?.let { message ->
        AlertDialog(
            onDismissRequest = { error = null },
            title = { Text("Couldn't save the order") },
            text = { AlertMessage(message) },
            confirmButton = { TextButton(onClick = { error = null }) { Text("OK") } },
        )
    }
}
