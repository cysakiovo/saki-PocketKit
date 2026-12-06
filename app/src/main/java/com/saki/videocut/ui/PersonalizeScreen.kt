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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.unit.dp
import com.saki.videocut.AppViewModel
import com.saki.videocut.Appearance
import com.saki.videocut.UiState

/**
 * 个性化页：外观 + 背景 + 顶栏 / 底栏不透明度。
 * 从「我的」页的入口进入，整页自带顶栏与返回按钮。
 */
@Composable
fun PersonalizeScreen(state: UiState, vm: AppViewModel) {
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
                    title = { Text("个性化") },
                    navigationIcon = {
                        IconButton(onClick = { vm.goHome() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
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
        val listState = rememberLazyListState()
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
                SectionCard("外观") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "深色模式",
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
                            text = "沉浸式全屏",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        Switch(
                            checked = a.immersive,
                            onCheckedChange = { vm.setAppearance(a.copy(immersive = it)) }
                        )
                    }
                    Text(
                        text = "隐藏状态栏和导航栏，内容铺满整屏；从屏幕边缘上滑可临时唤出系统栏。",
                        style = hintStyle,
                        color = hintColor
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text("主题色", style = MaterialTheme.typography.labelLarge)
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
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
                                Text(p.first, style = MaterialTheme.typography.labelSmall)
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
                            Text("自定义", style = MaterialTheme.typography.labelSmall)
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
                    Text("提示色", style = MaterialTheme.typography.labelLarge)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "默认跟随背景取色；关闭后固定用主题色",
                        style = hintStyle,
                        color = hintColor
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "跟随背景取色",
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
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        listOf(
                            "提示色" to LocalHintColor.current,
                            "导航条底色" to LocalBarColor.current,
                            "条上文字" to LocalOnBar.current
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
                                "已从背景图片取色：主色 #" + hex +
                                    "（亮度 " + (state.bgPalette.luminance * 100).toInt() + "%）"
                            } else {
                                "背景图片还没取到色，先用主题色"
                            },
                            style = hintStyle,
                            color = hintColor
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Text("导航样式", style = MaterialTheme.typography.labelLarge)
                    Spacer(modifier = Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = a.navStyle == 0,
                            onClick = { vm.setAppearance(a.copy(navStyle = 0)) },
                            label = { Text("底部导航栏") }
                        )
                        FilterChip(
                            selected = a.navStyle == 1,
                            onClick = { vm.setAppearance(a.copy(navStyle = 1)) },
                            label = { Text("侧边导航栏") }
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "侧边导航栏可点顶部的箭头收起成图标条；宽屏（平板 / 横屏）始终使用侧边栏。",
                        style = hintStyle,
                        color = hintColor
                    )
                }
            }

            item {
                SectionCard("背景") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = a.bgMode == 0,
                            onClick = { vm.setAppearance(a.copy(bgMode = 0)) },
                            label = { Text("纯色") }
                        )
                        FilterChip(
                            selected = a.bgMode == 1,
                            onClick = { vm.setAppearance(a.copy(bgMode = 1)) },
                            label = { Text("渐变") }
                        )
                        FilterChip(
                            selected = a.bgMode == 2,
                            onClick = { vm.setAppearance(a.copy(bgMode = 2)) },
                            label = { Text("自定义图片") }
                        )
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    if (a.bgMode == 1) {
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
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
                                    Text(p.first, style = MaterialTheme.typography.labelSmall)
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
                            Button(onClick = { picker.launch(arrayOf("image/*")) }) { Text("选择图片") }
                            if (a.imageUri.isNotBlank()) {
                                TextButton(
                                    onClick = { vm.setAppearance(a.copy(bgMode = 0, imageUri = "")) }
                                ) { Text("清除图片") }
                            }
                        }
                        if (a.imageUri.isBlank()) {
                            Text("还没有选图片", style = hintStyle, color = hintColor)
                        }
                        LabeledSlider(
                            label = "模糊",
                            value = a.blur,
                            range = 0f..30f,
                            valueText = a.blur.toInt().toString() + " dp"
                        ) { vm.setAppearance(a.copy(blur = it)) }
                    }
                    if (a.bgMode != 0) {
                        LabeledSlider(
                            label = "遮罩",
                            value = a.dim,
                            range = 0f..0.8f,
                            valueText = (a.dim * 100).toInt().toString() + "%"
                        ) { vm.setAppearance(a.copy(dim = it)) }
                    }
                    LabeledSlider(
                        label = "卡片透明度",
                        value = a.cardAlpha,
                        range = 0.4f..1f,
                        valueText = (a.cardAlpha * 100).toInt().toString() + "%"
                    ) { vm.setAppearance(a.copy(cardAlpha = it)) }
                    LabeledSlider(
                        label = "播放页详情卡片不透明度",
                        value = a.playerInfoAlpha,
                        range = 0.5f..1f,
                        valueText = (a.playerInfoAlpha * 100).toInt().toString() + "%"
                    ) { vm.setAppearance(a.copy(playerInfoAlpha = it)) }
                    Spacer(modifier = Modifier.height(4.dp))
                    TextButton(onClick = { vm.setAppearance(Appearance()) }) { Text("恢复默认外观") }
                }
            }

            item {
                SectionCard("顶栏 / 底栏") {
                    LabeledSlider(
                        label = "顶栏 / 底栏不透明度",
                        value = a.barAlpha,
                        range = 0f..1f,
                        valueText = (a.barAlpha * 100).toInt().toString() + "%"
                    ) { vm.setAppearance(a.copy(barAlpha = it)) }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "调低后自定义背景会从顶栏和底栏透出来，不再和页面割裂",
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
