package com.xishensoft.duocut.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** 首版只有深色单主题，取舍见 docs/duocut/首版功能范围.md。 */
@Composable
fun DuoCutTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Color(0xFF7BD88F),
            onPrimary = Color(0xFF0B1A10),
            background = Color(0xFF101214),
            onBackground = Color(0xFFE6E8EA),
            surface = Color(0xFF181B1F),
            onSurface = Color(0xFFE6E8EA),
        ),
        content = content,
    )
}
