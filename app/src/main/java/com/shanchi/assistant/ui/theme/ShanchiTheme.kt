package com.shanchi.assistant.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object ShanchiColors {
    val Background = Color(0xFFF5F9FF)
    val Surface = Color(0xFFFFFFFF)
    val SurfaceSubtle = Color(0xFFEDF4FF)
    val BorderSoft = Color(0xFFDCEAFF)
    val SkyBlue = Color(0xFF4A90F5)
    val SkyBlueLight = Color(0xFF7BB3FA)
    val SkyBlueMist = Color(0xFFE0EEFF)
    val SkyBlueDeep = Color(0xFF2563EB)
    val TextPrimary = Color(0xFF0F172A)
    val TextSecondary = Color(0xFF64748B)
    val SuccessSoft = Color(0xFF10B981)
    val WarningBg = Color(0xFFFFFBEB)
    val WarningText = Color(0xFFB45309)
    val ErrorSoft = Color(0xFFEF4444)
}

private val ShanchiColorScheme = lightColorScheme(
    primary = ShanchiColors.SkyBlue,
    onPrimary = Color.White,
    primaryContainer = ShanchiColors.SkyBlueMist,
    onPrimaryContainer = ShanchiColors.SkyBlueDeep,
    secondary = ShanchiColors.SkyBlueLight,
    onSecondary = Color.White,
    secondaryContainer = ShanchiColors.SurfaceSubtle,
    onSecondaryContainer = ShanchiColors.TextPrimary,
    background = ShanchiColors.Background,
    onBackground = ShanchiColors.TextPrimary,
    surface = ShanchiColors.Surface,
    onSurface = ShanchiColors.TextPrimary,
    surfaceVariant = ShanchiColors.SurfaceSubtle,
    onSurfaceVariant = ShanchiColors.TextSecondary,
    outline = ShanchiColors.BorderSoft,
    outlineVariant = ShanchiColors.BorderSoft,
    error = ShanchiColors.ErrorSoft,
    onError = Color.White
)

private val ShanchiTypography = Typography(
    headlineSmall = TextStyle(
        fontSize = 22.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.3).sp
    ),
    titleMedium = TextStyle(
        fontSize = 15.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.1).sp
    ),
    bodyLarge = TextStyle(
        fontSize = 16.sp,
        fontWeight = FontWeight.Normal,
        lineHeight = 22.sp
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        fontWeight = FontWeight.Normal,
        lineHeight = 20.sp
    ),
    bodySmall = TextStyle(
        fontSize = 12.sp,
        fontWeight = FontWeight.Normal,
        lineHeight = 17.sp
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        fontWeight = FontWeight.Medium
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp,
        fontWeight = FontWeight.Medium
    )
)

@Composable
fun ShanchiTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = ShanchiColorScheme,
        typography = ShanchiTypography,
        content = content
    )
}
