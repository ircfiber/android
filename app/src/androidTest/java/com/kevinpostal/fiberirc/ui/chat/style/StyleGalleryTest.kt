package com.kevinpostal.fiberirc.ui.chat.style

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kevinpostal.fiberirc.ui.theme.FiberIrcTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StyleGalleryTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun wideFigletPreviewScrollsInsideGallery() {
        val draft = ComposeStyleDraft("WWWWWWWW").apply { galleryFilter = "Standard" }
        compose.setContent {
            FiberIrcTheme {
                LazyColumn(Modifier.width(280.dp).testTag("gallery")) {
                    gallerySection(draft)
                }
            }
        }
        compose.onNodeWithTag("gallery").performScrollToNode(hasTestTag("styleGalleryCard"))
        val axis = SemanticsProperties.HorizontalScrollAxisRange
        val preview = hasAnyAncestor(hasTestTag("styleGalleryArt")) and SemanticsMatcher.keyIsDefined(axis)
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodes(preview, useUnmergedTree = true).fetchSemanticsNodes()
                .any { it.config[axis].maxValue() > 0f }
        }
        val art = compose.onNode(preview, useUnmergedTree = true)
        art.performScrollTo().performTouchInput { swipeLeft() }
        assertTrue(art.fetchSemanticsNode().config[axis].value() > 0f)
    }
}
