package com.kevinpostal.fiberirc.ui.media

import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.kevinpostal.fiberirc.data.media.FiberImageLoader
import com.kevinpostal.fiberirc.data.media.Upload
import com.kevinpostal.fiberirc.ui.components.NavBar
import com.kevinpostal.fiberirc.ui.components.NavDoneButton
import com.kevinpostal.fiberirc.ui.components.TextButton
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors

/**
 * A video or file upload full screen (File Uploads' preview for what [ImageViewerScreen] can't show): its thumbnail
 * (a video's frame, a PDF's first page, else the type icon), name, size and date, with Share (the link) and Delete.
 * No in-app playback.
 */
@Composable
fun UploadPreviewScreen(upload: Upload, onClose: () -> Unit, onDelete: () -> Unit) {
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val c = LocalFiberIrcColors.current
        val context = LocalContext.current
        val density = LocalDensity.current.density
        val shape = RoundedCornerShape(MediaPreviewRadius)
        Column(Modifier.fillMaxSize().background(c.groupedBackground)) {
            NavBar(title = upload.name, trailing = { NavDoneButton(onClose) })
            // Gaps as iOS's UploadPreviewViewController: box, margin, name, gutter, detail, margin, buttons.
            Column(
                Modifier.fillMaxSize().padding(horizontal = Grid.section),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Box(Modifier.size(120.dp).clip(shape).background(c.panel).border(1.dp, c.border, shape)) {
                    UploadPreview(upload, FiberImageLoader.maxPixel(120f, density), 48.dp)
                }
                Spacer(Modifier.height(Grid.margin))
                Text(upload.name, color = c.heading, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
                Spacer(Modifier.height(Grid.gutter))
                Text(
                    "${Formatter.formatFileSize(context, upload.size)} · ${mediaDate(upload.createdAt)}",
                    color = c.textSecondary,
                    style = MaterialTheme.typography.bodySmall,
                )
                Spacer(Modifier.height(Grid.margin))
                Row(horizontalArrangement = Arrangement.spacedBy(Grid.section)) {
                    TextButton(onClick = { context.startActivity(shareLink(upload.url)) }, modifier = Modifier.testTag("uploadPreviewShare")) {
                        Text("Share")
                    }
                    TextButton(destructive = true, onClick = onDelete, modifier = Modifier.testTag("uploadPreviewDelete")) {
                        Text("Delete")
                    }
                }
            }
        }
    }
}
