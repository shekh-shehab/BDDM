package com.shekh.bddm.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

// Legacy palette constants retained for compatibility across modules.
val PageDark = Color(0xFF0C0F16)
val SurfaceDark = Color(0xFF151A24)
val NeutralDark = Color(0xFF1F2736)
val TextDark = Color(0xFFF1F5F9)
val Text2Dark = Color(0xFF94A3B8)
val MutedDark = Color(0xFF64748B)
val AccentDark = Color(0xFF3B82F6)
val BgAccentDark = Color(0xFF1A2C52)
val TextAccentDark = Color(0xFF60A5FA)
val SuccessDark = Color(0xFF34D399)
val DangerDark = Color(0xFFFB7185)
val OrangeDark = Color(0xFFFBBF24)
val VioletDark = Color(0xFFA78BFA)
val PrimaryBtn = Color(0xFF2563EB)
val OnPrimaryBtn = Color.White

@Immutable
data class BDDMColors(
    val isDark: Boolean,
    val page: Color,
    val surface: Color,
    val surfaceElevated: Color,
    val neutral: Color,
    val border: Color,
    val borderStrong: Color,
    val text: Color,
    val textSecondary: Color,
    val muted: Color,
    val accent: Color,
    val onAccent: Color,
    val accentContainer: Color,
    val onAccentContainer: Color,
    val accentBorder: Color,
    val success: Color,
    val successBg: Color,
    val successFg: Color,
    val successBorder: Color,
    val warning: Color,
    val warningBg: Color,
    val warningFg: Color,
    val warningBorder: Color,
    val danger: Color,
    val dangerBg: Color,
    val dangerFg: Color,
    val dangerBorder: Color,
    val violet: Color,
    val violetBg: Color,
    val teal: Color,
    val tealBg: Color,
    val rose: Color,
    val roseBg: Color,
)

private val DarkPalette = BDDMColors(
    isDark = true,
    page = Color(0xFF0C0F16),
    surface = Color(0xFF151A24),
    surfaceElevated = Color(0xFF1B2230),
    neutral = Color(0xFF1E2635),
    border = Color(0xFF232C3D),
    borderStrong = Color(0xFF334155),
    text = Color(0xFFF1F5F9),
    textSecondary = Color(0xFF94A3B8),
    muted = Color(0xFF64748B),
    accent = Color(0xFF3B82F6),
    onAccent = Color.White,
    accentContainer = Color(0xFF17274A),
    onAccentContainer = Color(0xFF93C5FD),
    accentBorder = Color(0xFF264073),
    success = Color(0xFF34D399),
    successBg = Color(0xFF0B291E),
    successFg = Color(0xFF6EE7B7),
    successBorder = Color(0xFF14533C),
    warning = Color(0xFFFBBF24),
    warningBg = Color(0xFF2B1F09),
    warningFg = Color(0xFFFCD34D),
    warningBorder = Color(0xFF573D11),
    danger = Color(0xFFFB7185),
    dangerBg = Color(0xFF2D1119),
    dangerFg = Color(0xFFFDA4AF),
    dangerBorder = Color(0xFF5E1F30),
    violet = Color(0xFFA78BFA),
    violetBg = Color(0xFF211A3D),
    teal = Color(0xFF2DD4BF),
    tealBg = Color(0xFF0D2B2A),
    rose = Color(0xFFF472B6),
    roseBg = Color(0xFF2D1426),
)

private val LightPalette = BDDMColors(
    isDark = false,
    page = Color(0xFFF3F6FB),
    surface = Color(0xFFFFFFFF),
    surfaceElevated = Color(0xFFF8FAFD),
    neutral = Color(0xFFEBEEF5),
    border = Color(0xFFE3E9F3),
    borderStrong = Color(0xFFCBD5E1),
    text = Color(0xFF0F172A),
    textSecondary = Color(0xFF475569),
    muted = Color(0xFF64748B),
    accent = Color(0xFF2563EB),
    onAccent = Color.White,
    accentContainer = Color(0xFFEAF0FF),
    onAccentContainer = Color(0xFF1D4ED8),
    accentBorder = Color(0xFFC7D8FE),
    success = Color(0xFF16A34A),
    successBg = Color(0xFFE6F7F0),
    successFg = Color(0xFF0D8A5C),
    successBorder = Color(0xFFA7F3D0),
    warning = Color(0xFFD97706),
    warningBg = Color(0xFFFFF5E6),
    warningFg = Color(0xFFB45309),
    warningBorder = Color(0xFFFDE68A),
    danger = Color(0xFFDC2626),
    dangerBg = Color(0xFFFEF0F2),
    dangerFg = Color(0xFFBE123C),
    dangerBorder = Color(0xFFFECDD3),
    violet = Color(0xFF6344D4),
    violetBg = Color(0xFFEFEAFD),
    teal = Color(0xFF0D9488),
    tealBg = Color(0xFFE6F7F5),
    rose = Color(0xFFDB2777),
    roseBg = Color(0xFFFCE7F3),
)

val LocalBDDMColors = staticCompositionLocalOf { DarkPalette }

object BDDMTheme {
    val colors: BDDMColors
        @Composable
        @ReadOnlyComposable
        get() = LocalBDDMColors.current
}

/** Tabular numeral text style for speeds, sizes, percentages, ETAs, and counts. */
val TabularNumeralStyle = TextStyle(fontFeatureSettings = "tnum")

private val DarkColors = darkColorScheme(
    primary = DarkPalette.accent,
    onPrimary = DarkPalette.onAccent,
    primaryContainer = DarkPalette.accentContainer,
    onPrimaryContainer = DarkPalette.onAccentContainer,
    secondary = DarkPalette.onAccentContainer,
    onSecondary = DarkPalette.page,
    secondaryContainer = DarkPalette.neutral,
    onSecondaryContainer = DarkPalette.text,
    background = DarkPalette.page,
    onBackground = DarkPalette.text,
    surface = DarkPalette.surface,
    onSurface = DarkPalette.text,
    surfaceVariant = DarkPalette.neutral,
    onSurfaceVariant = DarkPalette.textSecondary,
    outline = DarkPalette.borderStrong,
    outlineVariant = DarkPalette.border,
    error = DarkPalette.danger,
    onError = Color.White,
    errorContainer = DarkPalette.dangerBg,
    onErrorContainer = DarkPalette.dangerFg,
)

private val LightColors = lightColorScheme(
    primary = LightPalette.accent,
    onPrimary = LightPalette.onAccent,
    primaryContainer = LightPalette.accentContainer,
    onPrimaryContainer = LightPalette.onAccentContainer,
    secondary = LightPalette.onAccentContainer,
    onSecondary = Color.White,
    secondaryContainer = LightPalette.neutral,
    onSecondaryContainer = LightPalette.text,
    background = LightPalette.page,
    onBackground = LightPalette.text,
    surface = LightPalette.surface,
    onSurface = LightPalette.text,
    surfaceVariant = LightPalette.neutral,
    onSurfaceVariant = LightPalette.textSecondary,
    outline = LightPalette.borderStrong,
    outlineVariant = LightPalette.border,
    error = LightPalette.danger,
    onError = Color.White,
    errorContainer = LightPalette.dangerBg,
    onErrorContainer = LightPalette.dangerFg,
)

private val BDDMTypography = Typography(
    headlineSmall = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 22.sp,
        lineHeight = 28.sp,
        letterSpacing = (-0.25).sp,
    ),
    titleLarge = TextStyle(
        fontWeight = FontWeight.Bold,
        fontSize = 19.sp,
        lineHeight = 25.sp,
        letterSpacing = (-0.2).sp,
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 21.sp,
        letterSpacing = (-0.1).sp,
    ),
    titleSmall = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 18.sp,
    ),
    bodyLarge = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp,
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    labelLarge = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 18.sp,
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 11.sp,
        lineHeight = 15.sp,
    ),
    labelSmall = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        lineHeight = 14.sp,
        letterSpacing = 0.2.sp,
    ),
)

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
fun BDDMTheme(theme: String, systemBars: Boolean = true, content: @Composable () -> Unit) {
    val dark = when (theme) {
        "light" -> false
        "dark" -> true
        else -> isSystemInDarkTheme()
    }
    val palette = if (dark) DarkPalette else LightPalette
    val view = LocalView.current
    if (systemBars && !view.isInEditMode) {
        SideEffect {
            val window = view.context.findActivity()?.window ?: return@SideEffect
            if (window.statusBarColor != android.graphics.Color.TRANSPARENT) {
                window.statusBarColor = palette.page.toArgb()
                window.navigationBarColor = palette.surface.toArgb()
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = !dark
                controller.isAppearanceLightNavigationBars = !dark
            }
        }
    }
    CompositionLocalProvider(LocalBDDMColors provides palette) {
        MaterialTheme(
            colorScheme = if (dark) DarkColors else LightColors,
            typography = BDDMTypography,
            content = content,
        )
    }
}
