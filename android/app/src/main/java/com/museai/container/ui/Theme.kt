package com.museai.container.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Palet Neo-Bento Editorial terinspirasi monitor.gtplabs.id:
 * Canvas Cream (#FAF4DF), Ink (#1B1B1F), Teal (#2A7566),
 * Yellow (#F6B531), Pink (#F4768B), Lavender (#AFAAF5), Orange (#F59A5B).
 */
object MuseColors {
    val CanvasBg = Color(0xFFFAF4DF)
    val SurfaceWhite = Color(0xFFFFFFFF)
    val SurfaceSand = Color(0xFFEFE7CB)
    val Ink = Color(0xFF1B1B1F)

    val TextPrimary = Color(0xFF1B1B1F)
    val TextSecondary = Color(0xFF46443C)
    val TextMuted = Color(0xFF5E5A4D)

    val Teal = Color(0xFF2A7566)
    val TealDeep = Color(0xFF1F5E52)
    val TealSoft = Color(0xFFBFE3D8)
    val TealBg = Color(0xFFE6F4EF)
    val TealInk = Color(0xFF14493F)

    val Yellow = Color(0xFFF6B531)
    val YellowSoft = Color(0xFFFFE08A)
    val YellowBg = Color(0xFFFFF6D4)
    val YellowInk = Color(0xFF5C3D00)

    val Pink = Color(0xFFF4768B)
    val PinkSoft = Color(0xFFFFC9D2)
    val PinkBg = Color(0xFFFFEDEF)
    val PinkDeep = Color(0xFFA3203E)

    val Lavender = Color(0xFFAFAAF5)
    val LavenderSoft = Color(0xFFD5D2FF)
    val LavenderBg = Color(0xFFEEEDFF)
    val LavenderDeep = Color(0xFF4F49C4)

    val Orange = Color(0xFFF59A5B)
    val OrangeSoft = Color(0xFFFFD2AE)
    val OrangeBg = Color(0xFFFFEBDB)
    val OrangeInk = Color(0xFF6E3300)

    val BorderSubtle = Color(0x1F1B1B1F)
    val BorderStrong = Color(0x381B1B1F)

    // Dark workspace tokens for WebView screen (muse.ai)
    val ObsidianBg = Color(0xFF060A07)
    val SurfaceGlass = Color(0xEB1B1B1F)
    val SurfaceElevated = Color(0xFF141816)
    val MintPrimary = Color(0xFF7BF1A8)
    val MintBright = Color(0xFFA3F7BE)
    val InkOnMint = Color(0xFF06110A)
    val WorkspaceTextPrimary = Color(0xFFF7F7F5)
    val WorkspaceTextSecondary = Color(0xFFB7C0B9)
    val WorkspaceTextMuted = Color(0xFF8A948D)
    val WorkspaceBorder = Color(0x33FFFFFF)

    val StatusActive = Teal
    val StatusNew = Yellow
    val DangerRed = Color(0xFFE5506A)
    val DangerInk = Color(0xFF8F1530)
}

private val MuseLightColorScheme = lightColorScheme(
    primary = MuseColors.Teal,
    onPrimary = Color.White,
    primaryContainer = MuseColors.TealBg,
    onPrimaryContainer = MuseColors.TealInk,
    secondary = MuseColors.Yellow,
    onSecondary = MuseColors.Ink,
    background = MuseColors.CanvasBg,
    onBackground = MuseColors.Ink,
    surface = MuseColors.SurfaceWhite,
    onSurface = MuseColors.Ink,
    surfaceVariant = MuseColors.SurfaceSand,
    onSurfaceVariant = MuseColors.TextSecondary,
    outline = MuseColors.BorderSubtle,
    error = MuseColors.DangerRed,
    onError = Color.White
)

val MuseTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.ExtraBold,
        fontSize = 32.sp,
        lineHeight = 36.sp,
        letterSpacing = (-0.8).sp,
        fontFeatureSettings = "tnum"
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.ExtraBold,
        fontSize = 22.sp,
        lineHeight = 27.sp,
        letterSpacing = (-0.4).sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontFeatureSettings = "tnum"
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontFeatureSettings = "tnum"
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontFeatureSettings = "tnum"
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 13.sp,
        lineHeight = 18.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontFeatureSettings = "tnum"
    )
)

@Composable
fun MuseVaultTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = MuseLightColorScheme,
        typography = MuseTypography,
        content = content
    )
}

@Composable
fun MonitorCanvasBackground(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MuseColors.CanvasBg),
        content = content
    )
}

@Composable
fun BentoCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(24.dp),
    containerColor: Color = MuseColors.SurfaceWhite,
    borderColor: Color = MuseColors.BorderSubtle,
    borderWidth: Dp = 1.dp,
    shadowElevation: Dp = 2.dp,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit
) {
    if (onClick != null) {
        Surface(
            onClick = onClick,
            modifier = modifier,
            shape = shape,
            color = containerColor,
            border = BorderStroke(borderWidth, borderColor),
            shadowElevation = shadowElevation,
            content = content
        )
    } else {
        Surface(
            modifier = modifier,
            shape = shape,
            color = containerColor,
            border = BorderStroke(borderWidth, borderColor),
            shadowElevation = shadowElevation,
            content = content
        )
    }
}
