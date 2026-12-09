// SPDX-License-Identifier: GPL-3.0-only
// Copyright (c) 2026 cysakiovo
package com.saki.videocut.photo.gallery

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.saki.videocut.R
import com.saki.videocut.ui.textPlateBackground

/**
 * 图库 tab：系统相册选图 + 已选网格。
 *
 * 设计约束（H2a / task-6）：
 * 1. 选图走 Photo Picker（PickMultipleVisualMedia），maxItems 传 [GalleryState.MAX_SELECTION]，
 *    传 Int.MAX_VALUE 会被系统直接拒绝（IllegalArgumentException）；
 * 2. 缩略图一律经 SafeBitmapDecoder 降采样，禁止 BitmapFactory 直读原图；
 * 3. 网格用 GridCells.Adaptive，360dp 窄屏两列、平板自动多列，不写死列数；
 * 4. 颜色全部走 MaterialTheme.colorScheme。
 *
 * @param emptyIconRes 空态图标，传模式自己的 outline 图标即可（0 表示不画图标）
 * @param onPick 点缩略图回调：宿主拿 Uri 去修图 tab
 */
@Composable
fun GalleryScreen(
    state: GalleryState,
    onPick: (List<Uri>) -> Unit,
    modifier: Modifier = Modifier,
    @DrawableRes emptyIconRes: Int = 0
) {
    var picking by remember { mutableStateOf(false) }

    // contract 要 remember 住：rememberLauncherForActivityResult 只在首次组合时读取 contract，
    // 每次重组新建实例虽然不会出错，但容易让人误以为改 maxItems 能生效。
    val contract = remember { ActivityResultContracts.PickMultipleVisualMedia(GalleryState.MAX_SELECTION) }
    val pickLauncher = rememberLauncherForActivityResult(contract) { uris ->
        picking = false
        if (uris.isNotEmpty()) {
            state.setPicks(uris)
            // 选完立刻把整批图交出去：图库不是终点，修图页才是。
            // 之前这里只 setPicks、不回调 onPick，用户选完图看着还在图库页，
            // 自己点底栏「修图」时又没有起始图，于是表现为「修图区检测不到图」。
            onPick(uris)
        }
    }

    val launchPicker: () -> Unit = {
        if (!picking) {
            picking = true
            val request = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            try {
                pickLauncher.launch(request)
            } catch (e: Exception) {
                // 设备上没有可用的相册选择器：把状态复位，界面保持可用
                picking = false
            }
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        GalleryToolbar(
            count = state.selectedCount,
            onPickClick = launchPicker,
            onClear = { state.clear() }
        )
        if (state.picks.isEmpty()) {
            GalleryEmptyState(iconRes = emptyIconRes, onPickClick = launchPicker)
        } else {
            PhotoGrid(state = state, onPick = { uri -> onPick(listOf(uri)) })
        }
    }
}

@Composable
private fun GalleryToolbar(
    count: Int,
    onPickClick: () -> Unit,
    onClear: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = stringResource(R.string.photo_gallery_selected_count, count),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        TextButton(onClick = onClear, enabled = count > 0) {
            Text(text = stringResource(R.string.photo_gallery_clear))
        }
        FilledTonalButton(onClick = onPickClick) {
            Text(text = stringResource(R.string.photo_gallery_pick))
        }
    }
}

@Composable
private fun GalleryEmptyState(
    @DrawableRes iconRes: Int,
    onPickClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        if (iconRes != 0) {
            Icon(
                painter = painterResource(id = iconRes),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(56.dp)
            )
            Spacer(modifier = Modifier.height(16.dp))
        }
        Text(
            text = stringResource(R.string.photo_gallery_empty_title),
            modifier = Modifier.textPlateBackground(),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.photo_gallery_empty_hint),
            modifier = Modifier.textPlateBackground(),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(20.dp))
        FilledTonalButton(onClick = onPickClick) {
            Text(text = stringResource(R.string.photo_gallery_pick))
        }
    }
}

@Composable
private fun PhotoGrid(
    state: GalleryState,
    onPick: (Uri) -> Unit
) {
    val picks = state.picks
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 110.dp),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        itemsIndexed(
            items = picks,
            key = { _, uri -> uri.toString() }
        ) { index, uri ->
            ThumbCell(
                state = state,
                uri = uri,
                order = index,
                onClick = { onPick(uri) }
            )
        }
    }
}

@Composable
private fun ThumbCell(
    state: GalleryState,
    uri: Uri,
    order: Int,
    onClick: () -> Unit
) {
    val load by rememberThumbnail(state, uri)
    val label = stringResource(R.string.photo_gallery_thumb_cd, order + 1)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick)
    ) {
        when (val current = load) {
            is ThumbLoad.Ready -> Image(
                bitmap = current.image,
                contentDescription = label,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )

            ThumbLoad.Loading -> CircularProgressIndicator(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(18.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.primary
            )

            ThumbLoad.Failed -> Text(
                text = stringResource(R.string.photo_gallery_decode_failed),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .align(Alignment.Center)
                    .textPlateBackground()
                    .padding(horizontal = 6.dp)
            )
        }

        // 序号角标：网格顺序就是批量处理（H3）的顺序，所以每张都带序号
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(6.dp)
                .size(22.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primary),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = (order + 1).toString(),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onPrimary
            )
        }
    }
}

/** 缩略图加载三态：只有 Ready 才画位图，Loading 转圈，Failed 显示占位文案。 */
private sealed class ThumbLoad {
    object Loading : ThumbLoad()
    object Failed : ThumbLoad()
    class Ready(val image: ImageBitmap) : ThumbLoad()
}

/**
 * 按 (state, uri) 缓存一次解码结果。
 *
 * 用 produceState 而不是 LaunchedEffect + mutableStateOf：格子滚出屏幕时协程会被取消，
 * 解码请求随之作废，不会在后台堆积；位图本身由 GalleryState 的 LRU 兜住。
 */
@Composable
@Suppress("ProduceStateDoesNotAssignValue")
private fun rememberThumbnail(state: GalleryState, uri: Uri): State<ThumbLoad> {
    val context = LocalContext.current
    // 赋值确实在 producer lambda 内（:291 的 value = next）。lint 的 ProduceStateDetector
    // 对「先算局部变量再赋给 value」这一形态识别不到，会误报，故在此显式压制。
    return produceState<ThumbLoad>(ThumbLoad.Loading, state, uri) {
        val bitmap = state.thumbnail(context, uri)
        val next = if (bitmap != null) ThumbLoad.Ready(bitmap.asImageBitmap()) else ThumbLoad.Failed
        value = next
    }
}
