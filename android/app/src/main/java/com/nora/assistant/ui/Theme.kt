package com.nora.assistant.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight

private val Ink = Color(0xFF1D1E1B)
private val Paper = Color(0xFFF3F1EA)
private val CardLine = Color(0xFFD8D4C8)
private val Moss = Color(0xFF33502F)
private val Rust = Color(0xFFB0562F)
private val Slate = Color(0xFF5C6058)

private val DarkInk = Color(0xFFE4E1D6)
private val DarkPaper = Color(0xFF191A17)
private val DarkCardLine = Color(0xFF34362F)
private val DarkMoss = Color(0xFF9CBF92)
private val DarkSlate = Color(0xFF8D9186)

private val LightScheme = lightColorScheme(
    primary = Moss,
    onPrimary = Paper,
    background = Paper,
    onBackground = Ink,
    surface = Paper,
    onSurface = Ink,
    surfaceVariant = Color(0xFFE9E6DC),
    onSurfaceVariant = Slate,
    outline = CardLine,
    error = Rust,
)

private val DarkScheme = darkColorScheme(
    primary = DarkMoss,
    onPrimary = DarkPaper,
    background = DarkPaper,
    onBackground = DarkInk,
    surface = DarkPaper,
    onSurface = DarkInk,
    surfaceVariant = Color(0xFF222420),
    onSurfaceVariant = DarkSlate,
    outline = DarkCardLine,
    error = Color(0xFFD08770),
)

val Mono = FontFamily.Monospace

@Composable
fun NoraTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    MaterialTheme(
        colorScheme = if (dark) DarkScheme else LightScheme,
        typography = Typography().let { t ->
            t.copy(
                titleMedium = t.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                labelMedium = t.labelMedium.copy(fontFamily = Mono, letterSpacing = t.labelMedium.letterSpacing),
            )
        },
        content = content,
    )
}
