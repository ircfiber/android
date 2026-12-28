package com.kevinpostal.fiberirc.ui.chat

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kevinpostal.fiberirc.data.irc.IrcFormatting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class ArtCanvasScreenshotTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun archivedPostRendersAsOneAlignedImage() {
        val lines = InstrumentationRegistry.getInstrumentation().context.assets
            .open("ansi-art-fixture.txt").bufferedReader().use { it.readLines().take(61) }
        assertEquals(61, lines.size)
        val rows = lines.map { checkNotNull(IrcFormatting.artRow(it, Color.White, ArtBackground)) }
        val columns = rows.maxOf { it.columns }
        compose.setContent {
            BoxWithConstraints(Modifier.fillMaxSize().background(ArtBackground)) {
                val width = minOf((maxWidth - 32.dp) / columns, maxHeight / 122, 8.4.dp)
                val cell = ArtCellSize(width, width * 2)
                Column {
                    rows.forEachIndexed { index, row ->
                        ArtLineItem("malcom", lines[index], ArtLayout(row, columns, false), cell, Color.White, TextStyle.Default)
                    }
                }
            }
        }
        compose.waitForIdle()
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        try {
            val colours = HashSet<Int>()
            for (y in 0 until bitmap.height step 5) for (x in 0 until bitmap.width step 5) colours.add(bitmap.getPixel(x, y))
            assertTrue("art retains multiple colours", colours.size > 4)
            val dir = checkNotNull(InstrumentationRegistry.getInstrumentation().targetContext.getExternalFilesDir(null))
            File(dir, "ansi-art-fixture.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
    }

    @Test fun allLegacyGlyphsDrawTheirExpectedSubcells() {
        val scalars = (0x1FB00..0x1FB6F).toList() + (0x1CD00..0x1CDE5).toList()
        val rows = scalars.map { checkNotNull(IrcFormatting.artRow(String(Character.toChars(it)), Color.White, ArtBackground)) }
        var density = 0f
        compose.setContent {
            density = LocalDensity.current.density
            Column(Modifier.testTag("glyphGrid").background(ArtBackground)) {
                rows.chunked(16).forEach { line ->
                    Row { line.forEach { row -> ArtCanvas(row, 8.dp, 16.dp, 1) } }
                }
            }
        }
        compose.waitForIdle()
        val bitmap = compose.onNodeWithTag("glyphGrid").captureToImage().asAndroidBitmap()
        try {
            scalars.forEachIndexed { index, scalar ->
                val width: Int
                val height: Int
                val masks: List<Int>
                when (scalar) {
                    in 0x1FB00..0x1FB3B -> {
                        width = 2; height = 3
                        val bits = ArtGeometry.sextantBits(scalar)
                        masks = (0 until height).map { (bits shr (it * 2)) and 3 }
                    }
                    in 0x1FB3C..0x1FB67 -> { width = 8; height = 8; masks = ArtGeometry.diagonalGeometry(scalar) }
                    in 0x1FB68..0x1FB6F -> { width = 8; height = 8; masks = ArtGeometry.quarterRects(scalar) }
                    else -> {
                        width = 2; height = 4
                        val bits = ArtGeometry.octantBits(scalar)
                        masks = (0 until height).map { (bits shr (it * 2)) and 3 }
                    }
                }
                for (y in 0 until height) for (x in 0 until width) {
                    val px = (((index % 16) * 8 + (x + 0.5f) * 8 / width) * density).roundToInt()
                    val py = (((index / 16) * 16 + (y + 0.5f) * 16 / height) * density).roundToInt()
                    val actual = AndroidColor.red(bitmap.getPixel(px, py)) > 127
                    val expected = masks[y] and (1 shl x) != 0
                    assertEquals("U+${scalar.toString(16)} subcell $x,$y", expected, actual)
                }
            }
        } finally {
            bitmap.recycle()
        }
    }
}
