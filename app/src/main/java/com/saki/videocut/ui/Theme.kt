package com.saki.videocut.ui

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.saki.videocut.Appearance
import com.saki.videocut.R
import androidx.compose.ui.graphics.lerp

/** 主题色预设。第 0 项是默认色（B 站粉）。first 是名称资源 id，UI 层用 stringResource 取本地化名。 */
val AccentPresets: List<Pair<Int, Color>> = listOf(
    R.string.app_accent_sakura to Color(0xFFFB7299),
    R.string.app_accent_sea to Color(0xFF00A1D6),
    R.string.app_accent_mint to Color(0xFF2CB67D),
    R.string.app_accent_dusk to Color(0xFF7C5CFF),
    R.string.app_accent_sunset to Color(0xFFFF8A3D)
)

/** accentIndex 在预设范围内用预设；-1（或越界）表示「自定义颜色」，取 appearance.customAccent。 */
fun accentColorOf(a: Appearance): Color {
    if (a.accentIndex in AccentPresets.indices) return AccentPresets[a.accentIndex].second
    val argb = a.customAccent
    return if (argb == 0L) AccentPresets[0].second else Color(argb)
}

/** 强调色上的文字颜色：亮色用深色字，暗色用白字，保证按钮文字看得清。 */
fun onAccentColor(accent: Color): Color {
    val lum = 0.2126f * accent.red + 0.7152f * accent.green + 0.0722f * accent.blue
    return if (lum > 0.6f) Color(0xFF18191C) else Color.White
}

/** 渐变背景预设。first 是名称资源 id，UI 层用 stringResource 取本地化名。 */
val GradientPresets: List<Pair<Int, List<Color>>> = listOf(
    R.string.app_gradient_sky to listOf(Color(0xFF8EC5FC), Color(0xFFE0C3FC)),
    R.string.app_gradient_sakura to listOf(Color(0xFFFFDEE9), Color(0xFFB5FFFC)),
    R.string.app_gradient_mint to listOf(Color(0xFFA8EDEA), Color(0xFFFED6E3)),
    R.string.app_gradient_sunset to listOf(Color(0xFFFFB199), Color(0xFFFF0844)),
    R.string.app_gradient_deepsea to listOf(Color(0xFF0F2027), Color(0xFF2C5364)),
    R.string.app_gradient_polar to listOf(Color(0xFF232526), Color(0xFF414345))
)

/** 卡片不透明度：让自定义背景能透出来 */
val LocalCardAlpha = staticCompositionLocalOf { 0.88f }

/** 提示色：默认跟随背景取色，锁定时等于主题色 */
val LocalHintColor = staticCompositionLocalOf { Color(0xFFFB7299) }

/** 直接印在背景层上的文字颜色（背景暗用浅色，背景亮用深色） */
val LocalOnBackground = staticCompositionLocalOf { Color(0xFF18191C) }

/** 导航条 / 工具条底色：不透明，与页面内容区分 */
val LocalBarColor = staticCompositionLocalOf { Color(0xFFFFFFFF) }

/** 导航条 / 工具条上的文字与图标颜色 */
val LocalOnBar = staticCompositionLocalOf { Color(0xFF18191C) }

@Composable
fun SakiVideoCutTheme(
    appearance: Appearance,
    palette: BgPalette = BgPalette(),
    content: @Composable () -> Unit
) {
    val accent = hintColorOf(appearance, palette)
    val onAccent = onAccentColor(accent)
    val onBg = if (backgroundLuminance(appearance, palette) < 0.5f) Color(0xFFF2F3F5) else Color(0xFF18191C)
    val scheme = if (appearance.dark) {
        darkColorScheme(
            primary = accent,
            onPrimary = onAccent,
            secondary = accent,
            onSecondary = onAccent,
            background = Color(0xFF0D0D0D),
            surface = Color(0xFF1A1A1A),
            surfaceVariant = Color(0xFF262626),
            onSurface = Color(0xFFE8E8E8),
            onSurfaceVariant = Color(0xFFB0B0B0)
        )
    } else {
        lightColorScheme(
            primary = accent,
            onPrimary = onAccent,
            secondary = accent,
            onSecondary = onAccent,
            background = Color(0xFFF1F2F3),
            surface = Color.White,
            surfaceVariant = Color(0xFFE3E5E7),
            onSurface = Color(0xFF18191C),
            onSurfaceVariant = Color(0xFF61666D)
        )
    }
    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(
            LocalCardAlpha provides appearance.cardAlpha,
            LocalHintColor provides accent,
            LocalOnBackground provides onBg,
            LocalBarColor provides barColorOf(appearance, palette),
            LocalOnBar provides onBarColorOf(appearance, palette)
        ) {
            content()
        }
    }
}

/** 全局背景：纯色 / 渐变预设 / 自定义图片，可叠加模糊与遮罩 */
@Composable
fun BackgroundLayer(appearance: Appearance) {
    val context = LocalContext.current
    var bmp by remember(appearance.imageUri, appearance.bgMode) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(appearance.imageUri, appearance.bgMode) {
        bmp = if (appearance.bgMode == 2 && appearance.imageUri.isNotBlank()) {
            ImageCache.loadLocal(context, appearance.imageUri)
        } else {
            null
        }
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        when (appearance.bgMode) {
            1 -> {
                val colors = GradientPresets[
                    appearance.gradientIndex.coerceIn(0, GradientPresets.lastIndex)
                ].second
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(colors)))
            }
            2 -> bmp?.let {
                Image(
                    bitmap = it.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier
                        .fillMaxSize()
                        .blur(appearance.blur.coerceIn(0f, 30f).dp),
                    contentScale = ContentScale.Crop
                )
            }
        }
        if (appearance.bgMode != 0) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = appearance.dim.coerceIn(0f, 0.85f))))
        }
    }
}

/** 顶栏/底栏/侧栏的底色：往提示色轻微偏一点，再按给定不透明度透出背景，不画分隔线。 */
@Composable
fun barSurfaceColor(alpha: Float): Color {
    return lerp(LocalBarColor.current, LocalHintColor.current, 0.06f).copy(alpha = alpha.coerceIn(0f, 1f))
}
