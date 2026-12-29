package com.smith.nrswitch

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Teal = Color(0xFF2FB0A5)

// primary is the text-button colour, so light mode uses a deeper teal that stays readable on white.
private val Dark = darkColorScheme(
    primary = Teal, onPrimary = Color.Black,
    background = Color.Black, onBackground = Color(0xFFF6EDE3),
    surfaceContainer = Color(0xFF101010), onSurface = Color(0xFFF6EDE3),
    onSurfaceVariant = Color(0xFFC7BCB0), error = Color(0xFFE37464),
)

private val Light = lightColorScheme(
    primary = Color(0xFF13756D), onPrimary = Color.White,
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
