package ru.greenmain.chat

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// Палитра: мох, лишайник и туман — спокойные зелёные с одним живым акцентом (росток).
val Sprout = Color(0xFF8CC63F)

private val Light = lightColorScheme(
    primary = Color(0xFF2F6B45),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFDCE8CF),
    onPrimaryContainer = Color(0xFF123524),
    secondary = Color(0xFF55705A),
    background = Color(0xFFF3F6EE),
    onBackground = Color(0xFF16241B),
    surface = Color(0xFFF3F6EE),
    onSurface = Color(0xFF16241B),
    surfaceVariant = Color(0xFFE4ECDA),
    onSurfaceVariant = Color(0xFF3F4F43),
    outline = Color(0xFF8A9A8C),
)

private val Dark = darkColorScheme(
    primary = Color(0xFF8FCB9B),
    onPrimary = Color(0xFF0B2A18),
    primaryContainer = Color(0xFF1E3D2B),
    onPrimaryContainer = Color(0xFFDCE8CF),
    secondary = Color(0xFFA9C4AE),
    background = Color(0xFF0E1A13),
    onBackground = Color(0xFFE6EFE4),
    surface = Color(0xFF0E1A13),
    onSurface = Color(0xFFE6EFE4),
    surfaceVariant = Color(0xFF1A2B21),
    onSurfaceVariant = Color(0xFFC9D8CB),
    outline = Color(0xFF6F8573),
)

// Заголовки и ответы модели — с засечками, как страница книги; интерфейс — без засечек.
private val GmTypography = Typography(
    displaySmall = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.Bold,
        fontSize = 38.sp,
        lineHeight = 42.sp,
        letterSpacing = (-1).sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 30.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.Serif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
        lineHeight = 24.sp,
    ),
)

/** Стиль текста ответов модели. */
val ReplyStyle = TextStyle(
    fontFamily = FontFamily.Serif,
    fontSize = 17.sp,
    lineHeight = 27.sp,
)

@Composable
fun GreenMainTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) Dark else Light,
        typography = GmTypography,
        content = content,
    )
}
