package com.saki.videocut.live

import android.widget.Toast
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
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.saki.videocut.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * 直播「发现」页 —— 直播广场。
 *
 * 和旧版最大的区别：不再让用户粘贴链接，而是一格一格的小卡片自己挑；
 * 平台切换也从输入框挪到卡片区右上角的「当前直播源:xxx」标识 + 下拉菜单。
 *
 * 点卡片 → [LiveRegistry.load] 走现有解析链路（房间信息 + 线路），成功后回调 onPlay，
 * 播放 / 全屏 / 系统栏复位全部沿用 [com.saki.videocut.live.player.LivePlayerScreen]，这里不碰。
 */
@Composable
fun LivePlazaScreen(onPlay: (LiveSession, Int) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var platformKey by rememberSaveable { mutableStateOf(LiveHttp.PLATFORM_BILIBILI) }
    var platformMenuOpen by remember { mutableStateOf(false) }
    var cards by remember { mutableStateOf<List<LiveCard>>(emptyList()) }
    var nextPage by remember { mutableIntStateOf(2) }
    var loading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var endReached by remember { mutableStateOf(false) }
    var openingRoomId by remember { mutableStateOf<String?>(null) }
    var refreshToken by remember { mutableIntStateOf(0) }
    var pasteOpen by rememberSaveable { mutableStateOf(false) }

    val platform = remember(platformKey) { LivePlatform.fromKey(platformKey) }

    fun retry() {
        refreshToken += 1
    }

    // 首屏 / 换平台 / 重试：都回到第一页
    LaunchedEffect(platformKey, refreshToken) {
        cards = emptyList()
        nextPage = 2
        failed = false
        endReached = false
        loading = true
        val result = fetchPage(platformKey, 1)
        loading = false
        result.fold(
            onSuccess = { list ->
                cards = list
                nextPage = 2
                endReached = list.isEmpty()
            },
            onFailure = { failed = true }
        )
    }

    fun loadMore() {
        if (loading || failed || endReached) return
        val page = nextPage
        val target = platformKey
        loading = true
        scope.launch {
            val result = fetchPage(target, page)
            loading = false
            result.fold(
                onSuccess = { list ->
                    if (list.isEmpty()) {
                        endReached = true
                    } else {
                        cards = cards + list
                        nextPage = page + 1
                    }
                },
                onFailure = { failed = true }
            )
        }
    }

    /** 卡片与直链共用的打开流程：解析 → 播放，失败走 Toast。 */
    fun openSource(key: String, sourceUrl: String) {
        if (openingRoomId != null) return
        openingRoomId = key
        scope.launch {
            try {
                val session = LiveRegistry.load(sourceUrl)
                onPlay(session, session.autoStartIndex())
            } catch (e: CancellationException) {
                throw e
            } catch (e: LiveException) {
                Toast.makeText(context, context.getString(e.reasonRes), Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(
                    context,
                    context.getString(R.string.live_plaza_open_failed),
                    Toast.LENGTH_SHORT
                ).show()
            } finally {
                openingRoomId = null
            }
        }
    }

    fun open(card: LiveCard) = openSource(card.roomId, card.sourceUrl)

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.live_plaza_title),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.live_plaza_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            SourceSelector(
                current = platform,
                expanded = platformMenuOpen,
                onExpandedChange = { platformMenuOpen = it },
                onPick = { picked ->
                    platformMenuOpen = false
                    if (picked.platform != platformKey) platformKey = picked.platform
                }
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(end = 16.dp, bottom = 2.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 次要入口：平台解决不了的 m3u8 / flv 直链
            TextButton(
                onClick = { pasteOpen = true },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
            ) {
                Text(
                    text = stringResource(R.string.live_plaza_paste_link),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        if (pasteOpen) {
            PasteLinkDialog(
                onDismiss = { pasteOpen = false },
                onStart = { url ->
                    pasteOpen = false
                    openSource(url, url)
                }
            )
        }

        Box(modifier = Modifier.fillMaxSize()) {
            when {
                cards.isEmpty() && failed -> PlazaError(
                    message = stringResource(R.string.live_plaza_error_load),
                    action = stringResource(R.string.live_plaza_retry),
                    onAction = { retry() }
                )

                cards.isEmpty() && loading -> PlazaLoading(
                    text = stringResource(R.string.live_plaza_loading)
                )

                cards.isEmpty() -> PlazaEmpty(text = stringResource(R.string.live_plaza_empty))

                else -> LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(items = cards, key = { it.roomId + "@" + it.platform }) { card ->
                        LivePlazaCard(card = card, onClick = { open(card) })
                    }
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        PlazaFooter(
                            loading = loading,
                            failed = failed,
                            endReached = endReached,
                            total = cards.size,
                            onRetry = { retry() },
                            onLoadMore = { loadMore() }
                        )
                    }
                }
            }

            if (openingRoomId != null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.28f)),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surface
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp
                            )
                            Text(
                                text = stringResource(R.string.live_plaza_opening),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }
        }
    }
}

/* -------------------------------------------------------------- 平台切换 */

@Composable
private fun SourceSelector(
    current: LivePlatform,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onPick: (LivePlatform) -> Unit
) {
    Box {
        Surface(
            onClick = { onExpandedChange(true) },
            shape = RoundedCornerShape(50),
            color = MaterialTheme.colorScheme.secondaryContainer
        ) {
            Row(
                modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.live_plaza_source_label, stringResource(current.labelRes)),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 1
                )
                Icon(
                    imageVector = Icons.Filled.ArrowDropDown,
                    contentDescription = stringResource(R.string.live_plaza_source_menu),
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { onExpandedChange(false) }
        ) {
            LivePlatform.values().forEach { item ->
                DropdownMenuItem(
                    text = {
                        Text(
                            text = stringResource(item.labelRes),
                            style = MaterialTheme.typography.bodySmall
                        )
                    },
                    onClick = { onPick(item) }
                )
            }
        }
    }
}

/* ---------------------------------------------------------------- 卡片 */

@Composable
private fun LivePlazaCard(card: LiveCard, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
            ) {
                RemoteImage(
                    url = card.coverUrl,
                    contentDescription = stringResource(
                        R.string.live_plaza_cover_desc,
                        card.anchor.ifBlank { card.title }
                    ),
                    modifier = Modifier.fillMaxSize(),
                    targetPx = 480
                )
                val online = card.online
                if (online != null && online > 0) {
                    Text(
                        text = formatOnline(online),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(6.dp)
                            .background(Color.Black.copy(alpha = 0.45f), RoundedCornerShape(6.dp))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                RemoteImage(
                    url = card.avatarUrl,
                    contentDescription = null,
                    modifier = Modifier
                        .size(26.dp)
                        .clip(CircleShape),
                    targetPx = 96,
                    lowMemory = false
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = card.anchor.ifBlank { stringResource(R.string.live_plaza_unknown_anchor) },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = card.title.ifBlank { card.area ?: "" },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

private fun formatOnline(value: Long): String = when {
    value >= 1_000_000L -> String.format(Locale.US, "%.1fM", value / 1_000_000.0)
    value >= 1_000L -> String.format(Locale.US, "%.1fK", value / 1_000.0)
    else -> value.toString()
}

/* -------------------------------------------------------------- 页脚 / 状态 */

@Composable
private fun PlazaFooter(
    loading: Boolean,
    failed: Boolean,
    endReached: Boolean,
    total: Int,
    onRetry: () -> Unit,
    onLoadMore: () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        when {
            failed -> Text(
                text = stringResource(R.string.live_plaza_error_load),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .clickable { onRetry() }
                    .padding(horizontal = 14.dp, vertical = 6.dp)
            )

            loading -> CircularProgressIndicator(
                modifier = Modifier.size(22.dp),
                strokeWidth = 2.dp
            )

            endReached -> Text(
                text = stringResource(R.string.live_plaza_no_more),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            else -> {
                // 滚到底部时自动续页；也保留一个可点的「加载更多」兜底
                LaunchedEffect(total) { onLoadMore() }
                Text(
                    text = stringResource(R.string.live_plaza_more),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .clickable { onLoadMore() }
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                )
            }
        }
    }
}

@Composable
private fun PlazaLoading(text: String) {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        CircularProgressIndicator(modifier = Modifier.size(26.dp), strokeWidth = 2.dp)
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun PlazaEmpty(text: String) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun PlazaError(message: String, action: String, onAction: () -> Unit) {
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(10.dp))
        Button(onClick = onAction) {
            Text(text = action)
        }
    }
}

/* ---------------------------------------------------------------- 数据 */

private suspend fun fetchPage(platform: String, page: Int): Result<List<LiveCard>> = try {
    Result.success(LiveCatalog.load(platform, page))
} catch (e: CancellationException) {
    throw e
} catch (e: Throwable) {
    Result.failure(e)
}
