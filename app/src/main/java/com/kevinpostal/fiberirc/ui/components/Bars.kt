package com.kevinpostal.fiberirc.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBackIosNew
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kevinpostal.fiberirc.ui.theme.Corners
import com.kevinpostal.fiberirc.ui.theme.Grid
import com.kevinpostal.fiberirc.ui.theme.LocalFiberIrcColors
import kotlin.math.max

/** Bar buttons' diameter and the navigation bar's row height (UIKit's, from iOS 26). */
private val BarButtonSize = 44.dp
private val BarHeight = 54.dp

/**
 * The navigation bar: [title] (over an optional [subtitle]) centred on the screen, round glass buttons in [leading] and
 * [trailing], and anything in [below] (a search field) on the same surface. It fills the status bar, or on a [PageSheet]
 * the space under the sheet's corners.
 */
@Composable
fun NavBar(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String = "",
    onTitleClick: (() -> Unit)? = null,
    titleModifier: Modifier = Modifier,
    subtitleModifier: Modifier = Modifier,
    leading: (@Composable RowScope.() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    titleContent: (@Composable () -> Unit)? = null,
    below: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val c = LocalFiberIrcColors.current
    Column(modifier.fillMaxWidth().background(c.navBar).classicBevel(c)) {
        Column(if (LocalInSheet.current) Modifier.padding(vertical = Grid.gutter) else Modifier.statusBarsPadding()) {
            CentredBar(
                leading = { if (leading != null) Row(horizontalArrangement = Arrangement.spacedBy(Grid.gutter), content = leading) },
                title = {
                    if (titleContent != null) titleContent() else Column(
                        (if (onTitleClick != null) Modifier.clip(Corners.field).clickable(onClick = onTitleClick) else Modifier),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            title,
                            color = c.heading,
                            fontSize = if (subtitle.isEmpty()) 16.sp else 17.sp,
                            fontWeight = if (subtitle.isEmpty()) FontWeight.SemiBold else FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                            modifier = titleModifier.semantics { heading() },
                        )
                        if (subtitle.isNotEmpty()) {
                            Text(
                                subtitle,
                                color = c.textSecondary,
                                fontSize = 12.sp,
                                lineHeight = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                                modifier = subtitleModifier,
                            )
                        }
                    }
                },
                trailing = { if (trailing != null) Row(horizontalArrangement = Arrangement.spacedBy(Grid.gutter), content = trailing) },
            )
            below?.invoke(this)
        }
        Separator(color = c.borderDark)
    }
}

/** UIKit's title placement: centred on the bar while it fits between the button groups, else within the space left. */
@Composable
private fun CentredBar(leading: @Composable () -> Unit, title: @Composable () -> Unit, trailing: @Composable () -> Unit) {
    Layout(
        contents = listOf({ Box { leading() } }, { Box { title() } }, { Box { trailing() } }),
        modifier = Modifier.fillMaxWidth().height(BarHeight).padding(horizontal = 16.dp),
    ) { (leadingM, titleM, trailingM), constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val l = leadingM.first().measure(loose)
        val t = trailingM.first().measure(loose)
        val gap = Grid.gutter.roundToPx()
        val left = if (l.width > 0) l.width + gap else 0
        val right = if (t.width > 0) t.width + gap else 0
        val room = max(0, constraints.maxWidth - left - right)
        val p = titleM.first().measure(Constraints(maxWidth = room, maxHeight = constraints.maxHeight))
        layout(constraints.maxWidth, constraints.maxHeight) {
            fun y(h: Int) = (constraints.maxHeight - h) / 2
            l.place(0, y(l.height))
            t.place(constraints.maxWidth - t.width, y(t.height))
            val centred = (constraints.maxWidth - p.width) / 2
            p.place(centred.coerceIn(left, max(left, constraints.maxWidth - right - p.width)), y(p.height))
        }
    }
}

@Composable
private fun Modifier.barButton(prominent: Boolean, enabled: Boolean): Modifier {
    val c = LocalFiberIrcColors.current
    return heightIn(min = BarButtonSize)
        .clip(c.buttonShape)
        .background(if (prominent && enabled) c.accent else if (c.classic) c.navBar else c.glassButton)
        .then(if (prominent && enabled || c.classic) Modifier else Modifier.border(0.5.dp, c.glassEdge, c.buttonShape))
        .classicBevel(c)
}

/** A round glass bar button. [prominent] fills it with the accent (Done, Save). */
@Composable
fun NavButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = Color.Unspecified,
    prominent: Boolean = false,
    enabled: Boolean = true,
    iconSize: Dp = 22.dp,
    onLongClick: (() -> Unit)? = null,
    onLongClickLabel: String? = null,
) {
    val c = LocalFiberIrcColors.current
    Box(
        modifier
            .barButton(prominent, enabled)
            .size(BarButtonSize)
            .combinedClickable(enabled = enabled, role = Role.Button, onLongClickLabel = onLongClickLabel, onLongClick = onLongClick, onClick = onClick)
            .semantics { this.contentDescription = contentDescription }
            .alpha(if (enabled) 1f else 0.4f),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = when {
                prominent && enabled -> c.onAccent
                tint != Color.Unspecified -> tint
                else -> c.heading
            },
            modifier = Modifier.size(iconSize),
        )
    }
}

/** A capsule bar button with a word in it ("Sort", "Save"). */
@Composable
fun NavTextButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, prominent: Boolean = false, enabled: Boolean = true) {
    val c = LocalFiberIrcColors.current
    Box(
        modifier
            .barButton(prominent, enabled)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp)
            .alpha(if (enabled) 1f else 0.4f),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = if (prominent && enabled) c.onAccent else c.heading, style = MaterialTheme.typography.labelLarge, maxLines = 1)
    }
}

/** Back on a pushed screen. */
@Composable
fun NavBackButton(onClick: () -> Unit, modifier: Modifier = Modifier) =
    NavButton(Icons.Rounded.ArrowBackIosNew, "Back", onClick, modifier, iconSize = 20.dp)

/** Cancel on a sheet: closes it without saving. */
@Composable
fun NavCloseButton(onClick: () -> Unit, modifier: Modifier = Modifier, label: String = "Cancel") =
    NavButton(Icons.Rounded.Close, label, onClick, modifier)

/** Done on a sheet: the filled checkmark. */
@Composable
fun NavDoneButton(onClick: () -> Unit, modifier: Modifier = Modifier, label: String = "Done", enabled: Boolean = true) =
    NavButton(Icons.Rounded.Check, label, onClick, modifier, prominent = true, enabled = enabled)

/** Neighbouring bar buttons in one glass capsule, as UIKit groups them. Holds [NavGroupButton]s. */
@Composable
fun NavButtonGroup(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) =
    Row(modifier.barButton(prominent = false, enabled = true).padding(horizontal = Grid.unit), content = content)

@Composable
fun NavGroupButton(icon: ImageVector, contentDescription: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Box(
        modifier
            .size(40.dp, BarButtonSize)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { this.contentDescription = contentDescription }
            .alpha(if (enabled) 1f else 0.4f),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = null, tint = LocalFiberIrcColors.current.heading, modifier = Modifier.size(22.dp)) }
}

/** One tab of [FloatingTabBar]. */
class TabItem(
    val title: String,
    val icon: ImageVector,
    val selectedIcon: ImageVector,
    val badge: String? = null,
    val testTag: String = "",
    val badgeDescription: String? = null,
)

/** Height of [FloatingTabBar]'s capsule. */
val TabBarHeight = 62.dp

/**
 * Space the floating bars cover at the bottom of the screen (system navigation bar included). Scrolling content draws
 * under them and adds this to its bottom content padding; content that must stay clear of them pads by it. Zero where
 * nothing floats (sheets, sign-in).
 */
val LocalBottomBarInset = staticCompositionLocalOf { 0.dp }

/** Floating glass footer with the current tab marked by its filled icon and the theme accent. */
@Composable
fun FloatingTabBar(items: List<TabItem>, selectedIndex: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val c = LocalFiberIrcColors.current
    Row(
        modifier
            .padding(horizontal = 21.dp)
            .widthIn(max = 420.dp)
            .fillMaxWidth()
            .height(TabBarHeight)
            .glass(c.buttonShape, fill = c.navBar.copy(alpha = 0.9f))
            .padding(Grid.unit),
    ) {
        items.forEachIndexed { i, item ->
            val on = i == selectedIndex
            Column(
                Modifier
                    .weight(1f)
                    .height(TabBarHeight - Grid.gutter)
                    .clip(c.buttonShape)
                    .background(if (on) c.accent else Color.Transparent)
                    .classicBevel(c)
                    .clickable(role = Role.Tab) { onSelect(i) }
                    .semantics { selected = on; item.badgeDescription?.let { stateDescription = it } }
                    .testTag(item.testTag),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                val tint = if (on) c.onAccent else c.heading
                Box {
                    Icon(if (on) item.selectedIcon else item.icon, contentDescription = null, tint = tint, modifier = Modifier.size(28.dp))
                    if (item.badge != null) CountBadge(item.badge, Modifier.align(Alignment.TopEnd).offset(x = 11.dp, y = (-3).dp))
                }
                Text(item.title, color = tint, fontSize = 10.sp, lineHeight = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
        }
    }
}

/** UIKit's red count badge. An empty [text] draws the dot. */
@Composable
fun CountBadge(text: String, modifier: Modifier = Modifier) {
    val c = LocalFiberIrcColors.current
    if (text.isEmpty()) {
        Box(modifier.size(10.dp).clip(Corners.capsule).background(c.badge))
        return
    }
    Box(
        modifier.widthIn(min = 18.dp).height(18.dp).clip(Corners.capsule).background(c.badge).padding(horizontal = 5.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = c.badgeText, fontSize = 11.sp, lineHeight = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}
