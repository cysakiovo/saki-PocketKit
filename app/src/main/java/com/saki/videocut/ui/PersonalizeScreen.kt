package com.saki.videocut.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.saki.videocut.AppViewModel
import com.saki.videocut.Appearance
import com.saki.videocut.UiState
import androidx.compose.ui.res.stringResource
import com.saki.videocut.R

/**
 * 个性化页：外观 + 背景 + 顶栏 / 底栏不透明度。
 * 从「我的」页的入口进入，整页自带顶栏与返回按钮。
 *
 * warm 由 AppShell 提前创建（滚动状态预创建），不传时自己建一份。
 */
@Composable
fun PersonalizeScreen(
    state: UiState,
    vm: AppViewModel,
    warm: PersonalizeWarmState = rememberPersonalizeWarmState()
) {
    val a = state.appearance
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            vm.setAppearance(a.copy(bgMode = 2, imageUri = uri.toString()))
        }
    }
    val hintColor = MaterialTheme.colorScheme.onSurfaceVariant
    val hintStyle = MaterialTheme.typography.bodySmall

    Scaffold(
        // 页面底色透明，让根部的自定义背景透出
        containerColor = Color.Transparent,
        topBar = {
            Column {
                TopAppBar(
                    title = { Text(stringResource(R.string.personalize_title)) },
                    navigationIcon = {
                        IconButton(onClick = { vm.goHome() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.personalize_back))
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = barSurfaceColor(a.barAlpha),
                        titleContentColor = LocalOnBar.current,
                        navigationIconContentColor = LocalOnBar.current,
                        actionIconContentColor = LocalOnBar.current
                    )
                )
            }
        }
    ) { inner ->
        val listState = warm.listState
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner)
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize(),
                state = listState,
                contentPadding = PaddingValues(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
            item {
                SectionCard(stringResource(R.string.personalize_section_appearance)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.personalize_dark_mode),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        Switch(
                            checked = a.dark,
                            onCheckedChange = { vm.setAppearance(a.copy(dark = it)) }
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.personalize_immersive),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        Switch(
                            checked = a.immersive,
                            onCheckedChange = { vm.setAppearance(a.copy(immersive = it)) }
                        )
                    }
                    Text(
                        text = stringResource(R.string.personalize_immersive_hint),
                        style = hintStyle,
                        color = hintColor
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(stringResource(R.string.personalize_accent), style = MaterialTheme.typography.labelLarge)
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.horizontalScroll(warm.accentScroll),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        AccentPresets.forEachIndexed { i, p ->
                            val selected = a.accentIndex == i
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.clickable { vm.setAppearance(a.copy(accentIndex = i)) }
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(CircleShape)
                                        .background(p.second)
                                        .border(
                                            width = if (selected) 3.dp else 1.dp,
                                            color = if (selected) {
                                                MaterialTheme.colorScheme.onSurface
                                            } else {
                                                Color.Transparent
                                            },
                                            shape = CircleShape
                                        )
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(stringResource(p.first), style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        // 自定义：点开后用调色盘任选颜色
                        val customSelected = a.accentIndex !in AccentPresets.indices
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.clickable {
                                vm.setAppearance(
                                    a.copy(
                                        accentIndex = -1,
                                        customAccent = if (a.customAccent == 0L) {
                                            AccentPresets[0].second.toArgb().toLong() and 0xFFFFFFFFL
                                        } else {
                                            a.customAccent
                                        }
                                    )
                                )
                            }
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(
                                        Brush.linearGradient(
                                            listOf(
                                                Color(0xFFFF5E7A),
                                                Color(0xFFFFC24B),
                                                Color(0xFF3DDC97),
                                                Color(0xFF3FA9F5),
                                                Color(0xFF9B6BFF)
                                            )
                                        )
                                    )
                                    .border(
                                        width = if (customSelected) 3.dp else 1.dp,
                                        color = if (customSelected) {
                                            MaterialTheme.colorScheme.onSurface
                                        } else {
                                            Color.Transparent
                                        },
                                        shape = CircleShape
                                    )
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(stringResource(R.string.personalize_custom), style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    if (a.accentIndex !in AccentPresets.indices) {
                        Spacer(modifier = Modifier.height(10.dp))
                        ColorPalettePicker(
                            initial = accentColorOf(a),
                            onColor = { c ->
                                vm.setAppearance(
                                    a.copy(
                                        accentIndex = -1,
                                        customAccent = c.toArgb().toLong() and 0xFFFFFFFFL
                                    )
                                )
                            }
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(stringResource(R.string.personalize_hint_color), style = MaterialTheme.typography.labelLarge)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.personalize_hint_color_desc),
                        style = hintStyle,
                        color = hintColor
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.personalize_follow_bg),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        // 字段名取反：hintLockAccent 为 true 表示锁定主题色
                        Switch(
                            checked = !a.hintLockAccent,
                            onCheckedChange = { vm.setAppearance(a.copy(hintLockAccent = !it)) }
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    // 取色预览：提示色 / 导航条底色 / 条上文字
                    Row(
                        modifier = Modifier.horizontalScroll(warm.previewScroll),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        listOf(
                            stringResource(R.string.personalize_hint_color) to LocalHintColor.current,
                            stringResource(R.string.personalize_bar_color) to LocalBarColor.current,
                            stringResource(R.string.personalize_on_bar) to LocalOnBar.current
                        ).forEach { (label, swatch) ->
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(28.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(swatch)
                                        .border(
                                            width = 1.dp,
                                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f),
                                            shape = RoundedCornerShape(8.dp)
                                        )
                                )
                                Text(label, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                    if (a.bgMode == 2) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = if (state.bgPalette.ready) {
                                val hex = (state.bgPalette.dominant.toArgb() and 0xFFFFFF)
                                    .toString(16)
                                    .uppercase()
                                    .padStart(6, '0')
                                stringResource(
                                    R.string.personalize_picked_from_bg,
                                    hex,
                                    (state.bgPalette.luminance * 100).toInt()
                                )
                            } else {
                                stringResource(R.string.personalize_pick_failed)
                            },
                            style = hintStyle,
                            color = hintColor
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(stringResource(R.string.personalize_nav_style), style = MaterialTheme.typography.labelLarge)
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = a.navStyle == 0,
                            onClick = { vm.setAppearance(a.copy(navStyle = 0)) },
                            label = { Text(stringResource(R.string.personalize_nav_bottom)) }
                        )
                        FilterChip(
                            selected = a.navStyle == 1,
                            onClick = { vm.setAppearance(a.copy(navStyle = 1)) },
                            label = { Text(stringResource(R.string.personalize_nav_side)) }
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.personalize_nav_side_hint),
                        style = hintStyle,
                        color = hintColor
                    )
                }
            }

            item {
                SectionCard(stringResource(R.string.personalize_section_background)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = a.bgMode == 0,
                            onClick = { vm.setAppearance(a.copy(bgMode = 0)) },
                            label = { Text(stringResource(R.string.personalize_bg_solid)) }
                        )
                        FilterChip(
                            selected = a.bgMode == 1,
                            onClick = { vm.setAppearance(a.copy(bgMode = 1)) },
                            label = { Text(stringResource(R.string.personalize_bg_gradient)) }
                        )
                        FilterChip(
                            selected = a.bgMode == 2,
                            onClick = { vm.setAppearance(a.copy(bgMode = 2)) },
                            label = { Text(stringResource(R.string.personalize_bg_image)) }
                        )
                    }
                    if (a.bgMode == 0) {
                        Row(
                            modifier = Modifier.horizontalScroll(warm.solidScroll),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            SolidPresets.forEachIndexed { i, p ->
                                val selected = a.solidIndex == i
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier.clickable {
                                        vm.setAppearance(a.copy(solidIndex = i))
                                    }
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(width = 72.dp, height = 46.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(
                                                if (i == 0) MaterialTheme.colorScheme.background else p.second
                                            )
                                            .border(
                                                width = if (selected) 3.dp else 1.dp,
                                                color = if (selected) {
                                                    MaterialTheme.colorScheme.onSurface
                                                } else {
                                                    MaterialTheme.colorScheme.outlineVariant
                                                },
                                                shape = RoundedCornerShape(12.dp)
                                            )
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(stringResource(p.first), style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                    if (a.bgMode == 1) {
                        Row(
                            modifier = Modifier.horizontalScroll(warm.gradientScroll),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            GradientPresets.forEachIndexed { i, p ->
                                val selected = a.gradientIndex == i
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier.clickable {
                                        vm.setAppearance(a.copy(gradientIndex = i))
                                    }
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(width = 72.dp, height = 46.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(Brush.verticalGradient(p.second))
                                            .border(
                                                width = if (selected) 3.dp else 1.dp,
                                                color = if (selected) {
                                                    MaterialTheme.colorScheme.onSurface
                                                } else {
                                                    Color.Transparent
                                                },
                                                shape = RoundedCornerShape(12.dp)
                                            )
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(stringResource(p.first), style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                    if (a.bgMode == 2) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Button(onClick = { picker.launch(arrayOf("image/*")) }) { Text(stringResource(R.string.personalize_choose_image)) }
                            if (a.imageUri.isNotBlank()) {
                                TextButton(
                                    onClick = { vm.setAppearance(a.copy(bgMode = 0, imageUri = "")) }
                                ) { Text(stringResource(R.string.personalize_clear_image)) }
                            }
                        }
                        if (a.imageUri.isBlank()) {
                            Text(stringResource(R.string.personalize_no_image), style = hintStyle, color = hintColor)
                        }
                        LabeledSlider(
                            label = stringResource(R.string.personalize_blur),
                            value = a.blur,
                            range = 0f..30f,
                            valueText = a.blur.toInt().toString() + " dp"
                        ) { vm.setAppearance(a.copy(blur = it)) }
                    }
                    if (a.bgMode != 0) {
                        LabeledSlider(
                            label = stringResource(R.string.personalize_dim),
                            value = a.dim,
                            range = 0f..0.8f,
                            valueText = (a.dim * 100).toInt().toString() + "%"
                        ) { vm.setAppearance(a.copy(dim = it)) }
                        Spacer(modifier = Modifier.height(6.dp))
                        DimPreview(a.dim)
                    }
                    LabeledSlider(
                        label = stringResource(R.string.personalize_card_alpha),
                        value = a.cardAlpha,
                        range = 0.4f..1f,
                        valueText = (a.cardAlpha * 100).toInt().toString() + "%"
                    ) { vm.setAppearance(a.copy(cardAlpha = it)) }
                    Spacer(modifier = Modifier.height(6.dp))
                    CardAlphaPreview(a.cardAlpha)
                    Spacer(modifier = Modifier.height(10.dp))
                    LabeledSlider(
                        label = stringResource(R.string.personalize_player_info_alpha),
                        value = a.playerInfoAlpha,
                        range = 0.5f..1f,
                        valueText = (a.playerInfoAlpha * 100).toInt().toString() + "%"
                    ) { vm.setAppearance(a.copy(playerInfoAlpha = it)) }
                    Spacer(modifier = Modifier.height(6.dp))
                    PlayerInfoAlphaPreview(a.playerInfoAlpha)
                    Spacer(modifier = Modifier.height(4.dp))
                    TextButton(onClick = { vm.setAppearance(Appearance()) }) { Text(stringResource(R.string.personalize_reset)) }
                }
            }

            item {
                SectionCard(stringResource(R.string.personalize_section_bar)) {
                    LabeledSlider(
                        label = stringResource(R.string.personalize_bar_alpha),
                        value = a.barAlpha,
                        range = 0f..1f,
                        valueText = (a.barAlpha * 100).toInt().toString() + "%"
                    ) { vm.setAppearance(a.copy(barAlpha = it)) }
                    Spacer(modifier = Modifier.height(6.dp))
                    BarAlphaPreview(a.barAlpha)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.personalize_bar_alpha_hint),
                        style = hintStyle,
                        color = hintColor
                    )
                }
            }

            item {
                SectionCard(stringResource(R.string.personalize_section_mode_icon)) {
                    LabeledSlider(
                        label = stringResource(R.string.personalize_mode_icon_alpha),
                        value = a.modeIconAlpha,
                        range = 0.04f..0.30f,
                        valueText = (a.modeIconAlpha * 100).toInt().toString() + "%"
                    ) { vm.setAppearance(a.copy(modeIconAlpha = it)) }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.personalize_mode_icon_alpha_hint),
                        style = hintStyle,
                        color = hintColor
                    )
                }
            }
            }
            VerticalScrollHint(listState, Modifier.align(Alignment.CenterEnd))
        }
    }
}

/* ---------- 透明度示例：跟随滑块实时变化 ---------- */

/** 示例里的文字占位条。 */
@Composable
private fun PreviewBar(width: Dp, height: Dp, alpha: Float) {
    Box(
        modifier = Modifier
            .width(width)
            .height(height)
            .clip(RoundedCornerShape(height / 2))
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = alpha))
    )
}

/** 示例底板：彩色渐变当"背景"，上层不透明度变化才看得出来。 */
@Composable
private fun AlphaPreviewStage(
    caption: String,
    content: @Composable BoxScope.() -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = caption,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(4.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(
                    Brush.horizontalGradient(
                        listOf(
                            MaterialTheme.colorScheme.primary,
                            MaterialTheme.colorScheme.tertiary,
                            MaterialTheme.colorScheme.secondary
                        )
                    )
                ),
            content = content
        )
    }
}

/** 卡片透明度示例：一张模拟列表卡片盖在彩色背景上。 */
@Composable
private fun CardAlphaPreview(alpha: Float) {
    AlphaPreviewStage(caption = stringResource(R.string.personalize_preview)) {
        Row(
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxWidth(0.72f)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surface.copy(alpha = alpha.coerceIn(0f, 1f)))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                PreviewBar(72.dp, 8.dp, 0.85f)
                PreviewBar(48.dp, 6.dp, 0.45f)
            }
        }
    }
}

/** 播放页详情卡片示例：压暗的"视频画面"上叠一张详情卡片。 */
@Composable
private fun PlayerInfoAlphaPreview(alpha: Float) {
    AlphaPreviewStage(caption = stringResource(R.string.personalize_preview)) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.55f))
        )
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(8.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surface.copy(alpha = alpha.coerceIn(0f, 1f)))
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            PreviewBar(64.dp, 8.dp, 0.85f)
            PreviewBar(40.dp, 6.dp, 0.45f)
        }
    }
}

/** 顶栏 / 底栏示例：彩色背景上压一条按 barAlpha 透出的栏。 */
@Composable
private fun BarAlphaPreview(alpha: Float) {
    AlphaPreviewStage(caption = stringResource(R.string.personalize_preview)) {
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(26.dp)
                .background(barSurfaceColor(alpha))
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PreviewBar(18.dp, 8.dp, 0.8f)
            Spacer(modifier = Modifier.width(8.dp))
            PreviewBar(52.dp, 8.dp, 0.55f)
        }
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(22.dp)
                .background(barSurfaceColor(alpha))
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            PreviewBar(22.dp, 7.dp, 0.6f)
            PreviewBar(22.dp, 7.dp, 0.6f)
            PreviewBar(22.dp, 7.dp, 0.6f)
            PreviewBar(22.dp, 7.dp, 0.6f)
        }
    }
}

/** 遮罩示例：彩色背景上盖一层按 dim 变暗的黑罩。 */
@Composable
private fun DimPreview(dim: Float) {
    AlphaPreviewStage(caption = stringResource(R.string.personalize_preview)) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = dim.coerceIn(0f, 0.85f)))
        )
    }
}
