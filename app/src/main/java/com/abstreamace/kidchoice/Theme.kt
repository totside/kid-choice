package com.abstreamace.kidchoice

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color

// App 的主色（藍色）
private val BluePrimary = Color(0xFF1976D2)
private val BluePrimaryDark = Color(0xFF90CAF9)

// 淺色配色方案（選擇畫面固定使用；設定畫面在系統淺色時使用）
val LightColors = lightColorScheme(
	primary = BluePrimary,
	onPrimary = Color.White,
	background = Color.White,
	onBackground = Color(0xFF1A1A1A),
	surface = Color.White,
	onSurface = Color(0xFF1A1A1A)
)

// 深色配色方案（設定畫面在系統深色時使用）
val DarkColors = darkColorScheme(
	primary = BluePrimaryDark,
	onPrimary = Color(0xFF0D2A4A),
	background = Color(0xFF121212),
	onBackground = Color(0xFFEDEDED),
	surface = Color(0xFF1E1E1E),
	onSurface = Color(0xFFEDEDED)
)
