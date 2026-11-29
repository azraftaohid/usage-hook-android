package me.azraftaohid.usagehook.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val TealPrimaryLight = Color(0xFF006874)
private val TealOnPrimaryLight = Color(0xFFFFFFFF)
private val TealPrimaryContainerLight = Color(0xFF9EEFFD)
private val TealOnPrimaryContainerLight = Color(0xFF001F24)

private val SlateSecondaryLight = Color(0xFF4A6267)
private val SlateOnSecondaryLight = Color(0xFFFFFFFF)
private val SlateSecondaryContainerLight = Color(0xFFCDE7EC)
private val SlateOnSecondaryContainerLight = Color(0xFF051F23)

private val AmberTertiaryLight = Color(0xFF8C4F00)
private val AmberOnTertiaryLight = Color(0xFFFFFFFF)
private val AmberTertiaryContainerLight = Color(0xFFFFDCC2)
private val AmberOnTertiaryContainerLight = Color(0xFF2D1600)

private val ErrorLight = Color(0xFFBA1A1A)
private val OnErrorLight = Color(0xFFFFFFFF)
private val ErrorContainerLight = Color(0xFFFFDAD6)
private val OnErrorContainerLight = Color(0xFF410002)

private val SurfaceLight = Color(0xFFF5FAFB)
private val OnSurfaceLight = Color(0xFF171D1E)
private val SurfaceVariantLight = Color(0xFFDBE4E6)
private val OnSurfaceVariantLight = Color(0xFF3F484A)
private val OutlineLight = Color(0xFF6F797A)
private val OutlineVariantLight = Color(0xFFBFC8CA)
private val SurfaceContainerLowLight = Color(0xFFEFF5F6)
private val SurfaceContainerLight = Color(0xFFE9EFF0)
private val SurfaceContainerHighLight = Color(0xFFE3E9EA)

private val TealPrimaryDark = Color(0xFF4FD8EB)
private val TealOnPrimaryDark = Color(0xFF00363D)
private val TealPrimaryContainerDark = Color(0xFF004F58)
private val TealOnPrimaryContainerDark = Color(0xFF9EEFFD)

private val SlateSecondaryDark = Color(0xFFB1CBD0)
private val SlateOnSecondaryDark = Color(0xFF1C3438)
private val SlateSecondaryContainerDark = Color(0xFF334B4F)
private val SlateOnSecondaryContainerDark = Color(0xFFCDE7EC)

private val AmberTertiaryDark = Color(0xFFFFB77B)
private val AmberOnTertiaryDark = Color(0xFF4B2800)
private val AmberTertiaryContainerDark = Color(0xFF6B3B00)
private val AmberOnTertiaryContainerDark = Color(0xFFFFDCC2)

private val ErrorDark = Color(0xFFFFB4AB)
private val OnErrorDark = Color(0xFF690005)
private val ErrorContainerDark = Color(0xFF93000A)
private val OnErrorContainerDark = Color(0xFFFFDAD6)

private val SurfaceDark = Color(0xFF0E1416)
private val OnSurfaceDark = Color(0xFFDEE3E5)
private val SurfaceVariantDark = Color(0xFF3F484A)
private val OnSurfaceVariantDark = Color(0xFFBFC8CA)
private val OutlineDark = Color(0xFF899294)
private val OutlineVariantDark = Color(0xFF3F484A)
private val SurfaceContainerLowDark = Color(0xFF171D1E)
private val SurfaceContainerDark = Color(0xFF1B2122)
private val SurfaceContainerHighDark = Color(0xFF252B2D)

private val LightColors = lightColorScheme(
    primary = TealPrimaryLight,
    onPrimary = TealOnPrimaryLight,
    primaryContainer = TealPrimaryContainerLight,
    onPrimaryContainer = TealOnPrimaryContainerLight,
    secondary = SlateSecondaryLight,
    onSecondary = SlateOnSecondaryLight,
    secondaryContainer = SlateSecondaryContainerLight,
    onSecondaryContainer = SlateOnSecondaryContainerLight,
    tertiary = AmberTertiaryLight,
    onTertiary = AmberOnTertiaryLight,
    tertiaryContainer = AmberTertiaryContainerLight,
    onTertiaryContainer = AmberOnTertiaryContainerLight,
    error = ErrorLight,
    onError = OnErrorLight,
    errorContainer = ErrorContainerLight,
    onErrorContainer = OnErrorContainerLight,
    background = SurfaceLight,
    onBackground = OnSurfaceLight,
    surface = SurfaceLight,
    onSurface = OnSurfaceLight,
    surfaceVariant = SurfaceVariantLight,
    onSurfaceVariant = OnSurfaceVariantLight,
    outline = OutlineLight,
    outlineVariant = OutlineVariantLight,
    surfaceContainerLow = SurfaceContainerLowLight,
    surfaceContainer = SurfaceContainerLight,
    surfaceContainerHigh = SurfaceContainerHighLight
)

private val DarkColors = darkColorScheme(
    primary = TealPrimaryDark,
    onPrimary = TealOnPrimaryDark,
    primaryContainer = TealPrimaryContainerDark,
    onPrimaryContainer = TealOnPrimaryContainerDark,
    secondary = SlateSecondaryDark,
    onSecondary = SlateOnSecondaryDark,
    secondaryContainer = SlateSecondaryContainerDark,
    onSecondaryContainer = SlateOnSecondaryContainerDark,
    tertiary = AmberTertiaryDark,
    onTertiary = AmberOnTertiaryDark,
    tertiaryContainer = AmberTertiaryContainerDark,
    onTertiaryContainer = AmberOnTertiaryContainerDark,
    error = ErrorDark,
    onError = OnErrorDark,
    errorContainer = ErrorContainerDark,
    onErrorContainer = OnErrorContainerDark,
    background = SurfaceDark,
    onBackground = OnSurfaceDark,
    surface = SurfaceDark,
    onSurface = OnSurfaceDark,
    surfaceVariant = SurfaceVariantDark,
    onSurfaceVariant = OnSurfaceVariantDark,
    outline = OutlineDark,
    outlineVariant = OutlineVariantDark,
    surfaceContainerLow = SurfaceContainerLowDark,
    surfaceContainer = SurfaceContainerDark,
    surfaceContainerHigh = SurfaceContainerHighDark
)

val UsageHookTypography = Typography(
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.2).sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 21.sp,
        letterSpacing = 0.sp
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.1.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 17.sp
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 15.sp
    )
)

val UsageHookShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp)
)

@Composable
fun UsageHookTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColors
        else -> LightColors
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = UsageHookTypography,
        shapes = UsageHookShapes,
        content = content
    )
}
