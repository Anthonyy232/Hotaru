package com.anthonyla.hotaru.ui.kit

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.meta.spatial.uiset.theme.SpatialShapeSizes
import com.meta.spatial.uiset.theme.SpatialTheme
import com.meta.spatial.uiset.theme.SpatialTypography
import com.meta.spatial.uiset.theme.darkSpatialColorScheme
import com.meta.spatial.uiset.theme.interFontFamily

object HotaruColors {
    val Text = Color.White
    val TextSecondary = Color.White.copy(alpha = 0.75f)
    val TextTertiary = Color.White.copy(alpha = 0.55f)
    val Fill = Color.White.copy(alpha = 0.1f)
    val FillSelected = Color.White.copy(alpha = 0.24f)
    val Recess = Color.Black.copy(alpha = 0.25f)
    val Separator = Color.White.copy(alpha = 0.12f)
    val Scrim = Color.Black.copy(alpha = 0.6f)
    val ScrimLight = Color.Black.copy(alpha = 0.3f)
    val Glow = Color(0xFFFFBE7A)
    val OnGlow = Color.Black
    val Red = Color(0xFFFF453A)
}

object HotaruDimens {
    val xs: Dp = 4.dp
    val sm: Dp = 8.dp
    val md: Dp = 12.dp
    val lg: Dp = 16.dp
    val xl: Dp = 24.dp
    val gutter: Dp = 32.dp
    val section: Dp = 48.dp

    val hairline: Dp = 1.dp
    val icon: Dp = 24.dp
    val hitTarget: Dp = 48.dp
    val hitTargetPrimary: Dp = 60.dp
    val targetGap: Dp = 16.dp
    val readingWidth: Dp = 720.dp
}

object HotaruShapes {
    val tag: Shape = RoundedCornerShape(SpatialShapeSizes.twoXS)
    val row: Shape = RoundedCornerShape(SpatialShapeSizes.small)
    val card: Shape = RoundedCornerShape(SpatialShapeSizes.medium)
    val group: Shape = RoundedCornerShape(SpatialShapeSizes.large)
    val pane: Shape = RoundedCornerShape(SpatialShapeSizes.twoXL)
    val window: Shape = RoundedCornerShape(SpatialShapeSizes.threeXL)
    val pill: Shape = CircleShape
}

object HotaruMotion {
    const val quickMs = 200
    const val standardMs = 350
    const val liftScale = 1.04f
}

private fun type(size: Int, lineHeight: Int, weight: FontWeight) =
    TextStyle(
        fontFamily = interFontFamily,
        fontWeight = weight,
        fontSize = size.sp,
        lineHeight = lineHeight.sp,
        letterSpacing = if (size >= 20) (-0.02).em else 0.em,
    )

private val Typography =
    SpatialTypography(
        headline1Strong = type(26, 32, FontWeight.Bold),
        headline1 = type(26, 32, FontWeight.Medium),
        headline2Strong = type(20, 26, FontWeight.Bold),
        headline2 = type(20, 26, FontWeight.Medium),
        headline3Strong = type(16, 22, FontWeight.Bold),
        headline3 = type(16, 22, FontWeight.Medium),
        body1Strong = type(14, 20, FontWeight.Bold),
        body1 = type(14, 20, FontWeight.Medium),
        body2Strong = type(12, 16, FontWeight.Bold),
        body2 = type(12, 16, FontWeight.Medium),
    )

val DisplayStyle = type(40, 46, FontWeight.Bold)

private val Colors =
    darkSpatialColorScheme()
        .copy(
            primaryButton = HotaruColors.Text,
            secondaryButton = HotaruColors.Fill,
            negativeButton = HotaruColors.Red,
            sideNavBackground = HotaruColors.Recess,
            hover = Color.White.copy(alpha = 0.08f),
            pressed = Color.White.copy(alpha = 0.16f),
            active = HotaruColors.Glow,
            positive = HotaruColors.Glow,
            negative = HotaruColors.Red,
            progressBarOnMedia = HotaruColors.FillSelected,
            progressOnMedia = HotaruColors.Glow,
        )

/** Keep SpatialTheme inside MaterialTheme so hover highlights take precedence over Material ripples. */
@Composable
fun HotaruTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = darkColorScheme(primary = HotaruColors.Text)) {
        SpatialTheme(colorScheme = Colors, typography = Typography) {
            CompositionLocalProvider(
                LocalContentColor provides HotaruColors.Text,
                LocalTextStyle provides SpatialTheme.typography.body1,
                content = content,
            )
        }
    }
}
