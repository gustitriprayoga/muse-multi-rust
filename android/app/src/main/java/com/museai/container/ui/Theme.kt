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
    // Palet light bento sesuai muse-design-spec-20261218.md.
    val CanvasBg = Color(0xFFF3F4F7)
    val SurfaceWhite = Color(0xFFFFFFFF)
    val SurfaceSand = Color(0xFFF1F3F7)
    val Ink = Color(0xFF0F172A)

    val TextPrimary = Color(0xFF0F172A)
    val TextSecondary = Color(0xFF4B5A73)
    val TextMuted = Color(0xFF5B687D)

    val Teal = Color(0xFF1D4ED8)
    val TealDeep = Color(0xFF1E40AF)
    val TealSoft = Color(0xFFBFDBFE)
    val TealBg = Color(0xFFEFF6FF)
    val TealInk = Color(0xFF1D4ED8)

    val Yellow = Color(0xFFF59E0B)
    val YellowSoft = Color(0xFFFDE68A)
    val YellowBg = Color(0xFFFEF3C7)
    val YellowInk = Color(0xFF92400E)

    val Pink = Color(0xFFEF4444)
    val PinkSoft = Color(0xFFFCA5A5)
    val PinkBg = Color(0xFFFEF2F2)
    val PinkDeep = Color(0xFFB91C1C)

    val Lavender = Color(0xFF6366F1)
    val LavenderSoft = Color(0xFFA5B4FC)
    val LavenderBg = Color(0xFFEEF2FF)
    val LavenderDeep = Color(0xFF4338CA)

    val Orange = Color(0xFF10B981)
    val OrangeSoft = Color(0xFFA7F3D0)
    val OrangeBg = Color(0xFFD1FAE5)
    val OrangeInk = Color(0xFF047857)

    val BorderSubtle = Color(0xFFE2E6EE)
    val BorderStrong = Color(0xFFCBD5E1)

    // Overlay workspace gelap untuk halaman muse.ai (bukan tema aplikasi).
    val ObsidianBg = Color(0xFF0B1220)
    val SurfaceGlass = Color(0xEB111827)
    val SurfaceElevated = Color(0xFF111827)
    val MintPrimary = Color(0xFF34D399)
    val MintBright = Color(0xFF6EE7B7)
    val InkOnMint = Color(0xFF052E1B)
    val WorkspaceTextPrimary = Color(0xFFF8FAFC)
    val WorkspaceTextSecondary = Color(0xFFCBD5E1)
    val WorkspaceTextMuted = Color(0xFF94A3B8)
    val WorkspaceBorder = Color(0x33FFFFFF)

    val StatusActive = Color(0xFF047857)
    val StatusNew = Color(0xFFB45309)
    val DangerRed = Color(0xFFB91C1C)
    val DangerInk = Color(0xFF7F1D1D)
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
    shape: Shape = RoundedCornerShape(18.dp),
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
