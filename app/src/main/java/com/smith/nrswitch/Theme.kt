package com.smith.nrswitch

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Violet = Color(0xFF8A6BDB)

// primary is the text-button colour, so light mode uses a deeper violet that stays readable on white.
private val Dark = darkColorScheme(
    primary = Violet, onPrimary = Color.Black,
    secondaryContainer = Color(0xFF261F3D), onSecondaryContainer = Color(0xFFC9B8F5),
    background = Color.Black, onBackground = Color(0xFFF6EDE3),
    surfaceContainer = Color(0xFF101010), onSurface = Color(0xFFF6EDE3),
    onSurfaceVariant = Color(0xFFC7BCB0), error = Color(0xFFE37464),
)

private val Light = lightColorScheme(
    primary = Color(0xFF6A4BC0), onPrimary = Color.White,
    secondaryContainer = Color(0xFFE0D8F2), onSecondaryContainer = Color(0xFF3A2A6E),
    background = Color.White, onBackground = Color(0xFF171615),
    surfaceContainer = Color(0xFFF4F4F5), onSurface = Color(0xFF171615),
    onSurfaceVariant = Color(0xFF55555B), error = Color(0xFFA93828),
)

@Composable
fun SwitchTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = if (isSystemInDarkTheme()) Dark else Light,
    typography = AppTypography,
    content = content,
)
