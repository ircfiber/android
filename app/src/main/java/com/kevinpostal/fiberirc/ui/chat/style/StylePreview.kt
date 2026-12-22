package com.kevinpostal.fiberirc.ui.chat.style

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import com.kevinpostal.fiberirc.data.irc.ArtRow
import com.kevinpostal.fiberirc.data.irc.IrcFormatting
import com.kevinpostal.fiberirc.ui.chat.ArtBackground
import com.kevinpostal.fiberirc.ui.chat.ArtCanvas
import com.kevinpostal.fiberirc.ui.chat.ArtGeometry
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import com.kevinpostal.fiberirc.ui.theme.legible

/**
 * Rendered IRC lines drawn as the chat log draws them (ports iOS `IRCLinesCanvas`): block-art
 * lines as seamless [ArtCanvas] grids sharing one fitted cell size, every other line as monospace
 * text. Always on the black art background, so the default foreground is light in both appearances
 * (iOS forces its canvas dark for the same reason).
 */
@Composable
fun StyleLines(lines: List<String>, wrapText: Boolean, modifier: Modifier = Modifier) {
    val c = LocalFiberIrcColors.current
    // iOS resolves `chatText` under a forced-dark trait here; the dark value is #CCCCCC.
    val text = if (c.dark) c.chatText else Color(0xFFCCCCCC)
    val density = LocalDensity.current.density
    BoxWithConstraints(modifier.fillMaxWidth().background(ArtBackground)) {
        val containerWidth = maxWidth
        val blocks = remember(lines, containerWidth, density, text) {
            planBlocks(lines, containerWidth, density, text)
        }
        val scroll = if (wrapText) Modifier else Modifier.horizontalScroll(rememberScrollState())
        Column(Modifier.fillMaxWidth().then(scroll)) {
            for (block in blocks) {
                when (block) {
                    is PreviewBlock.Art -> {
                        for (row in block.rows) {
                            ArtCanvas(row, block.cellWidth, block.cellHeight, block.columns)
                        }
                    }
                    is PreviewBlock.Text -> {
                        Text(
                            IrcFormatting.toAnnotatedString(block.line, text, ArtBackground) { legible(it, true) },
                            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                            softWrap = wrapText,
                            maxLines = if (wrapText) Int.MAX_VALUE else 1,
                        )
                    }
                }
            }
        }
    }
}

private sealed interface PreviewBlock {
    data class Art(val rows: List<ArtRow>, val columns: Int, val cellWidth: Dp, val cellHeight: Dp) : PreviewBlock
    data class Text(val line: String) : PreviewBlock
}

private fun planBlocks(lines: List<String>, containerWidth: Dp, density: Float, text: Color): List<PreviewBlock> {
    val out = ArrayList<PreviewBlock>()
    var pending = ArrayList<ArtRow>()
    fun flush() {
        if (pending.isEmpty()) return
        val columns = pending.maxOf { it.columns }.coerceAtLeast(1)
        val size = ArtGeometry.cellSize(containerWidth, columns, density)
        out += PreviewBlock.Art(pending, columns, size.width, size.height)
        pending = ArrayList()
    }
    for (line in lines) {
        val row = IrcFormatting.artRow(line, text, ArtBackground)
        if (row == null) {
            flush()
            out += PreviewBlock.Text(line)
        } else {
            pending += row
        }
    }
    flush()
    return out
}
