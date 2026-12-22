package com.kevinpostal.fiberirc.ui.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private fun style(size: Int, line: Int, weight: FontWeight = FontWeight.Normal) =
    TextStyle(fontSize = size.sp, lineHeight = line.sp, fontWeight = weight, letterSpacing = 0.sp)

/**
 * UIKit's text styles at the default text size, by the role that uses them here: `title*` headline and subheadline
 * weights, `body*` body / subheadline / footnote, `label*` button text / caption / caption 2. No tracking, as SF Pro
 * sets none at these sizes.
 */
val FiberIrcTypography = Typography(
    displayLarge = style(34, 41, FontWeight.Bold),
    displayMedium = style(28, 34, FontWeight.Bold),
    displaySmall = style(28, 34),
    headlineLarge = style(28, 34, FontWeight.SemiBold),
    headlineMedium = style(22, 28, FontWeight.SemiBold),
    headlineSmall = style(20, 25, FontWeight.SemiBold),
    titleLarge = style(17, 22, FontWeight.SemiBold),
    titleMedium = style(17, 22, FontWeight.SemiBold),
    titleSmall = style(15, 20, FontWeight.SemiBold),
    bodyLarge = style(17, 22),
    bodyMedium = style(15, 20),
    bodySmall = style(13, 18),
    labelLarge = style(17, 22, FontWeight.Medium),
    labelMedium = style(12, 16),
    labelSmall = style(11, 13),
)

val FiberIrcShapes = Shapes(
    extraSmall = RoundedCornerShape(6.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(26.dp),
    extraLarge = RoundedCornerShape(34.dp),
)

/** Corner shapes of the iOS surfaces the components draw. */
object Corners {
    /** Buttons, chips, switches, search fields, segmented controls. */
    val capsule = CircleShape
    /** Inset grouped list cards. */
    val card = RoundedCornerShape(26.dp)
    /** Alerts and action sheets. */
    val alert = RoundedCornerShape(34.dp)
    /** Pop-up menus. */
    val menu = RoundedCornerShape(28.dp)
    /** Page sheets: the top corners. */
    val sheet = RoundedCornerShape(topStart = 38.dp, topEnd = 38.dp)
    /** Settings tiles. */
    val tile = RoundedCornerShape(20.dp)
    /** Bordered form fields and media frames. */
    val field = RoundedCornerShape(6.dp)
}
