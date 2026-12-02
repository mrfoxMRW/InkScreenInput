package com.mrwmrfox.inkscreeninput.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

/**
 * 完全遵循 Material Design 3 原生规范的主题：
 *   - 不定义任何自定义品牌色，浅色 / 深色使用 M3 基线配色（lightColorScheme / darkColorScheme）
 *   - Android 12（API 31）及以上启用动态取色（DynamicColor），跟随用户壁纸
 *   - 字体沿用系统默认字体（Typography 默认值，Roboto / 各厂商系统字体），不做自定义
 */
@Composable
fun InkScreenInputTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }

        darkTheme -> darkColorScheme()
        else -> lightColorScheme()
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography(),
        content = content
    )
}
