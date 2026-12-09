package com.saki.videocut.live

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.saki.videocut.R
import com.saki.videocut.egg.EggLines
import com.saki.videocut.egg.EggScene
import com.saki.videocut.live.player.LivePlayerScreen
import com.saki.videocut.mode.ModeEnv
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 直播模式宿主（H5）。
 *
 * 三个 tab 由 env.tab.id 分发（S0 契约里 LIVE 的 tab id 是 discover / favorite / history）。
 * 播放页是本文件内部的 Dialog 覆盖层，不改 AppShell：直播播放属于模式内部状态，
 * 走 Screen.Player 会和视频播放页抢同一套骨架。
 */
// C-egg: 进入直播模式的一次性提示停留时长
private const val EGG_ENTER_HINT_MS = 4_000L

@Composable
fun LiveModeHost(env: ModeEnv) {
    val context = LocalContext.current
    // prefs 在首次组合时初始化，之后的读写都走 LiveStore 内部的单例
    remember(context) {
        LiveStore.init(context)
        true
    }

    var playing by remember { mutableStateOf<LiveSession?>(null) }
    var playingIndex by remember { mutableIntStateOf(0) }
    // C-egg: EggScene.LIVE_MODE_ENTER —— 进入直播模式时的一次性提示，4 秒后自动消失
    var eggEnterHint by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        delay(EGG_ENTER_HINT_MS)
        eggEnterHint = false
    }

    Box(modifier = Modifier.fillMaxSize().padding(env.innerPadding)) {
        when (env.tab.id) {
            "favorite" -> LiveFavoriteTab(
                tabIndex = env.tabIndex,
                onPlay = { session, index ->
                    playing = session
                    playingIndex = index
                }
            )

            "history" -> LiveHistoryTab(
                tabIndex = env.tabIndex,
                onPlay = { session, index ->
                    playing = session
                    playingIndex = index
                }
            )

            // 发现页 = 直播广场：封面卡片墙 + 右上角直播源切换（见 LivePlazaScreen.kt）
            else -> LivePlazaScreen(
                onPlay = { session, index ->
                    playing = session
                    playingIndex = index
                }
            )
        }
        // C-egg: EggScene.LIVE_MODE_ENTER —— 收藏 tab 让位给空态梗，避免同屏两条梗
        if (eggEnterHint && env.tab.id != "favorite") {
            Text(
                text = stringResource(EggLines.textRes(EggScene.LIVE_MODE_ENTER)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.8f),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 16.dp, vertical = 20.dp)
            )
        }
    }

    playing?.let { session ->
        LivePlayerScreen(
            room = session.room,
            streams = session.streams,
            startIndex = playingIndex,
            noteRes = session.noteRes,
            onClose = { playing = null },
            onPlayed = { stream ->
                LiveStore.recordHistory(LiveStore.entryOf(session.room, stream.quality))
            }
        )
    }
}

/* ------------------------------------------------------------------ 收藏页 */

@Composable
private fun LiveFavoriteTab(tabIndex: Int, onPlay: (LiveSession, Int) -> Unit) {
    val scope = rememberCoroutineScope()
    var refreshToken by remember { mutableIntStateOf(0) }
    var busyUrl by remember { mutableStateOf<String?>(null) }
    var errorRes by remember { mutableStateOf<Int?>(null) }
    val items = remember(refreshToken, tabIndex) { LiveStore.favorites() }

    fun open(entry: LiveStore.LiveEntry) {
        if (busyUrl != null) return
        busyUrl = entry.url
        errorRes = null
        scope.launch {
            val (session, err) = loadSessionOrError(entry.url)
            busyUrl = null
            if (session == null || session.streams.isEmpty()) {
                errorRes = err ?: session?.noteRes ?: R.string.live_error_empty
            } else {
                onPlay(session, session.autoStartIndex())
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text(
            text = stringResource(R.string.tab_live_favorite),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        errorRes?.let { res ->
            Spacer(modifier = Modifier.height(8.dp))
            HintCard(
                text = stringResource(res),
                container = MaterialTheme.colorScheme.errorContainer,
                content = MaterialTheme.colorScheme.onErrorContainer
            )
        }
        if (items.isEmpty()) {
            // C-egg: EggScene.FAVORITES_EMPTY
            EmptyState(textRes = R.string.live_empty_favorite, eggScene = EggScene.FAVORITES_EMPTY)
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 8.dp)
            ) {
                items(items, key = { it.url }) { entry ->
                    EntryRow(
                        entry = entry,
                        busy = busyUrl == entry.url,
                        onClick = { open(entry) },
                        onDelete = {
                            LiveStore.removeFavorite(entry.url)
                            refreshToken += 1
                        }
                    )
                }
            }
        }
    }
}

/* ------------------------------------------------------------------ 历史页 */

@Composable
private fun LiveHistoryTab(tabIndex: Int, onPlay: (LiveSession, Int) -> Unit) {
    val scope = rememberCoroutineScope()
    var refreshToken by remember { mutableIntStateOf(0) }
    var busyUrl by remember { mutableStateOf<String?>(null) }
    var errorRes by remember { mutableStateOf<Int?>(null) }
    var askClear by remember { mutableStateOf(false) }
    val items = remember(refreshToken, tabIndex) { LiveStore.history() }

    fun open(entry: LiveStore.LiveEntry) {
        if (busyUrl != null) return
        busyUrl = entry.url
        errorRes = null
        scope.launch {
            val (session, err) = loadSessionOrError(entry.url)
            busyUrl = null
            if (session == null || session.streams.isEmpty()) {
                errorRes = err ?: session?.noteRes ?: R.string.live_error_empty
            } else {
                onPlay(session, session.autoStartIndex())
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.tab_live_history),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f)
            )
            if (items.isNotEmpty()) {
                TextButton(onClick = { askClear = true }) {
                    Text(stringResource(R.string.live_action_delete))
                }
            }
        }
        Text(
            text = stringResource(R.string.live_history_limit, LiveStore.HISTORY_LIMIT),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        errorRes?.let { res ->
            Spacer(modifier = Modifier.height(8.dp))
            HintCard(
                text = stringResource(res),
                container = MaterialTheme.colorScheme.errorContainer,
                content = MaterialTheme.colorScheme.onErrorContainer
            )
        }
        if (items.isEmpty()) {
            EmptyState(textRes = R.string.live_empty_history)
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 8.dp)
            ) {
                items(items, key = { it.url }) { entry ->
                    EntryRow(
                        entry = entry,
                        busy = busyUrl == entry.url,
                        onClick = { open(entry) },
                        onDelete = {
                            LiveStore.removeHistory(entry.url)
                            refreshToken += 1
                        }
                    )
                }
            }
        }
    }

    if (askClear) {
        AlertDialog(
            onDismissRequest = { askClear = false },
            title = { Text(stringResource(R.string.live_confirm_clear_title)) },
            text = { Text(stringResource(R.string.live_confirm_clear_message)) },
            confirmButton = {
                TextButton(onClick = {
                    LiveStore.clearHistory()
                    askClear = false
                    refreshToken += 1
                }) { Text(stringResource(R.string.live_action_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { askClear = false }) {
                    Text(stringResource(R.string.live_action_cancel))
                }
            }
        )
    }
}

/* ------------------------------------------------------------------ 共用小件 */

@Composable
private fun EntryRow(
    entry: LiveStore.LiveEntry,
    busy: Boolean,
    onClick: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !busy, onClick = onClick),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.title.ifBlank { entry.url },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(LiveRegistry.platformLabelRes(entry.platform)),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (entry.anchor.isNotBlank()) {
                        Text(
                            text = entry.anchor,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (entry.savedAt > 0L) {
                        Text(
                            text = formatTime(entry.savedAt),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            if (busy) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp
                )
            } else {
                IconButton(onClick = onDelete) {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = stringResource(R.string.live_action_delete),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun HintCard(text: String, container: androidx.compose.ui.graphics.Color, content: androidx.compose.ui.graphics.Color) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.small,
        color = container
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = content,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
        )
    }
}

@Composable
private fun EmptyState(textRes: Int, eggScene: EggScene? = null) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = stringResource(textRes),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            // C-egg: EggScene.FAVORITES_EMPTY（梗挂在原有空态文案下方，不改原文案）
            if (eggScene != null) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = stringResource(EggLines.textRes(eggScene)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.8f)
                )
            }
        }
    }
}

/**
 * 解析一条 URL。
 * @return 成功时 (session, null)；失败时 (null, 字符串资源 id)。
 *         解析到了房间但拿不到线路（斗鱼）也算成功，由调用方看 session.streams / noteRes 决定怎么提示。
 */
private suspend fun loadSessionOrError(url: String): Pair<LiveSession?, Int?> = try {
    LiveRegistry.load(url) to null
} catch (e: LiveException) {
    null to e.reasonRes
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    null to R.string.live_error_network
}

private fun formatTime(millis: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(millis))
