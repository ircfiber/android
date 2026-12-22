package com.kevinpostal.fiberirc.ui.media

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kevinpostal.fiberirc.data.media.UploadCategory
import com.kevinpostal.fiberirc.ui.components.glass
import com.kevinpostal.fiberirc.ui.theme.Corners
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors

private val Filters: List<Triple<String, ImageVector, UploadCategory?>> = listOf(
    Triple("All", Icons.Outlined.GridView, null),
    Triple("Images", Icons.Outlined.Image, UploadCategory.Image),
    Triple("Videos", Icons.Outlined.Movie, UploadCategory.Video),
    Triple("Files", Icons.Outlined.Description, UploadCategory.File),
)

/**
 * File Uploads' type filter (ports `UploadFilterStrip`): the type's icon in a glass circle ([Grid.tapTarget], easy
 * to tap), the accent fill while chosen. No text: the icon's label is its accessibility description.
 */
@Composable
internal fun UploadFilterChips(filter: UploadCategory?, onSelect: (UploadCategory?) -> Unit, modifier: Modifier = Modifier) {
    val c = LocalFiberIrcColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(Grid.tapTarget)
            .padding(horizontal = Grid.margin)
            .testTag("uploadsFilter"),
        horizontalArrangement = Arrangement.spacedBy(Grid.gutter),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for ((label, icon, value) in Filters) {
            val selected = value == filter
            Box(
                Modifier
                    .size(Grid.tapTarget)
                    .glass(Corners.capsule, fill = if (selected) c.accent else Color.Unspecified)
                    .clickable(role = Role.Button) { onSelect(value) }
                    .semantics {
                        contentDescription = label
                        this.selected = selected
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = if (selected) c.onAccent else c.chatText,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}
