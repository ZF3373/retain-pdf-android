package com.retainpdf.android.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Green = Color(0xFF1F5E4D)
private val GreenLight = Color(0xFFA5D6C5)
private val Amber = Color(0xFFB8860B)

private val LightColors = lightColorScheme(
    primary = Green,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD7EAE2),
    onPrimaryContainer = Color(0xFF0E3A2E),
    secondary = Amber,
    secondaryContainer = Color(0xFFF6E7C1),
    surface = Color(0xFFFBF9F4),
    surfaceVariant = Color(0xFFEFECE3),
    background = Color(0xFFFBF9F4),
)

private val DarkColors = darkColorScheme(
    primary = GreenLight,
    onPrimary = Color(0xFF0E3A2E),
    primaryContainer = Color(0xFF2A5A4B),
    onPrimaryContainer = Color(0xFFD7EAE2),
    secondary = Color(0xFFE3C567),
)

@Composable
fun RetainTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors,
        content = content,
    )
}
