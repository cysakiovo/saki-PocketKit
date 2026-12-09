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

/**
 * 纯色背景预设。第 0 项是「跟随主题」（不画色块，用主题默认底色），
 * 其余是固定纯色。first 是名称资源 id，UI 层用 stringResource 取本地化名。
 */
val SolidPresets: List<Pair<Int, Color>> = listOf(
    R.string.app_solid_default to Color(0x00000000),
    R.string.app_solid_straw to Color(0xFFE5BF67),
    R.string.app_solid_meadow to Color(0xFF4A7C4D),
    R.string.app_solid_ink to Color(0xFF0A0C0F),
    R.string.app_solid_taro to Color(0xFFC88FFE),
    R.string.app_solid_dusty to Color(0xFF7AA6C7),
    R.string.app_solid_coffee to Color(0xFF3D221C),
    R.string.app_solid_seasalt to Color(0xFFB3D7ED),
    R.string.app_solid_cocoa to Color(0xFF643521),
    R.string.app_solid_ebony to Color(0xFF555D50),
    R.string.app_solid_tearose to Color(0xFFF4C2C3),
    R.string.app_solid_edgypink to Color(0xFFD63B74),
    R.string.app_solid_charcoal to Color(0xFF2A2D2F),
    R.string.app_solid_toffee to Color(0xFF8FC43B),
    R.string.app_solid_wisteria to Color(0xFF5D55A1),
    R.string.app_solid_pearl to Color(0xFFFFFFFF),
    R.string.app_solid_midnight to Color(0xFF000000),
    R.string.app_solid_pumpkin to Color(0xFFFF7045),
    R.string.app_solid_pine to Color(0xFF00A9A9),
    R.string.app_solid_mineral to Color(0xFF680DAE),
    R.string.app_solid_neon to Color(0xFFF6FE10)
)

/** 纯色背景实际要画的颜色；solidIndex 为 0（跟随主题）或越界时返回 null。 */
fun solidColorOf(a: Appearance): Color? {
    if (a.solidIndex <= 0 || a.solidIndex > SolidPresets.lastIndex) return null
    return SolidPresets[a.solidIndex].second
}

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
            background = Color(0xFF101114),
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
            background = Color(0xFFF2F1EE),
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
            0 -> solidColorOf(appearance)?.let {
                Box(Modifier.fillMaxSize().background(it))
            }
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

/**
 * 文字底衬的颜色下限（用户需求 m04806 第 3 条「所有显示文字的地方加小卡片垫底」）。
 *
 * 自定义背景（图片 / 渐变）透出来时，直接叠在背景上的文字容易和背景糊成一片。
 * 文字底衬不透明度跟随「个性化」里的卡片不透明度走，但不会低于这个值：
 * 用户把卡片调得再透，文字底下也留一层看得清的底子。
 */
const val TEXT_PLATE_MIN_ALPHA = 0.86f

/** 文字底衬色：底栏色与提示色的极轻混合，再按卡片不透明度（带下限）叠一层。 */
@Composable
fun textPlateColor(): Color {
    val alpha = LocalCardAlpha.current.coerceIn(TEXT_PLATE_MIN_ALPHA, 1f)
    return lerp(LocalBarColor.current, LocalHintColor.current, 0.03f).copy(alpha = alpha)
}

/** 顶栏/底栏/侧栏的底色：往提示色轻微偏一点，再按给定不透明度透出背景，不画分隔线。 */
@Composable
fun barSurfaceColor(alpha: Float): Color {
    return lerp(LocalBarColor.current, LocalHintColor.current, 0.06f).copy(alpha = alpha.coerceIn(0f, 1f))
}
