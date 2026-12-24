package com.saki.videocut.ui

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.saki.videocut.AppViewModel
import com.saki.videocut.HistoryEntry
import com.saki.videocut.UiState
import com.saki.videocut.egg.EggLines
import com.saki.videocut.egg.EggScene
import com.saki.videocut.data.HistorySortKey
import com.saki.videocut.data.applyQuery
import com.saki.videocut.data.searchByKeyword
import com.saki.videocut.data.sourceOptions
import com.saki.videocut.R
import com.saki.videocut.model.Platform
import androidx.compose.ui.res.stringResource
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay

@Composable
fun HistoryScreen(state: UiState, vm: AppViewModel, pad: PaddingValues) {
    var query by rememberSaveable { mutableStateOf("") }
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    // 来源列表跟着数据走：只列实际出现过的平台，不写死
    val sources = remember(state.history) { sourceOptions(state.history) }
    // 选中的来源已经被删光时按「全部」显示，避免列表卡在空结果上
    val activeSource = state.historyQuery.source.takeIf { sources.contains(it) } ?: ""
    val list = remember(state.history, query, state.historyQuery, activeSource) {
        applyQuery(
            searchByKeyword(state.history, query),
            state.historyQuery.copy(source = activeSource)
        )
    }

    val listState = rememberLazyListState()
    var highlightOn by remember { mutableStateOf(false) }

    LaunchedEffect(state.historyFocus, list) {
        if (state.historyFocus != 0L) {
            val idx = list.indexOfFirst { it.timestamp == state.historyFocus }
            if (idx < 0) {
                if (query.isNotEmpty()) {
                    query = ""
                } else if (activeSource.isNotBlank() &&
                    state.history.any { it.timestamp == state.historyFocus }
                ) {
                    // 目标记录被来源筛选挡住了，先放开筛选再定位
                    vm.setHistorySource("")
                } else {
                    vm.clearHistoryFocus()
                }
            } else {
                listState.animateScrollToItem(idx + 1)
                highlightOn = true
                delay(2500)
                highlightOn = false
                vm.clearHistoryFocus()
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(pad)
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize(),
            state = listState,
            contentPadding = PaddingValues(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            item {
                SectionCard(title = "") {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        placeholder = { Text(stringResource(R.string.history_search_placeholder)) },
                        leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                        trailingIcon = {
                            if (query.isNotEmpty()) {
                                IconButton(onClick = { query = "" }) {
                                    Icon(Icons.Outlined.Close, contentDescription = stringResource(R.string.history_clear))
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (state.history.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilterChip(
                                selected = activeSource.isBlank(),
                                onClick = { vm.setHistorySource("") },
                                label = { Text(stringResource(R.string.history_source_all)) }
                            )
                            sources.forEach { id ->
                                FilterChip(
                                    selected = activeSource == id,
                                    onClick = { vm.setHistorySource(id) },
                                    label = { Text(Platform.fromId(id).displayName()) }
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            HistorySortKey.entries.forEach { key ->
                                val selected = state.historyQuery.sortKey == key
                                FilterChip(
                                    selected = selected,
                                    // 点新键回到降序，再点一次当前键切换升降序
                                    onClick = { vm.setHistorySort(key) },
                                    label = {
                                        Text(
                                            text = sortLabel(key) + if (!selected) {
                                                ""
                                            } else if (state.historyQuery.ascending) {
                                                " ↑"
                                            } else {
                                                " ↓"
                                            }
                                        )
                                    }
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.history_total_count, list.size),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = { confirmClear = true },
                            enabled = state.history.isNotEmpty()
                        ) { Text(stringResource(R.string.history_clear_history)) }
                    }
                }
            }
            if (list.isEmpty()) {
                item {
                    EmptyHint(
                        text = if (state.history.isEmpty()) stringResource(R.string.history_empty) else stringResource(R.string.history_no_match),
                        // C-egg: EggScene.VIDEO_LIST_EMPTY —— 只在确实没有任何历史记录时叠加；筛选无结果(history_no_match)不加梗
                        eggScene = if (state.history.isEmpty()) EggScene.VIDEO_LIST_EMPTY else null
                    )
                }
            }
            items(
                items = list,
                key = { it.platform + ":" + it.bvid + "@" + it.timestamp }
            ) { entry ->
                HistoryRow(
                    entry = entry,
                    onOpen = { vm.openHistory(entry) },
                    onDelete = { vm.deleteHistory(entry) },
                    onCopyLink = { vm.copyHistoryLink(entry) },
                    onPreview = { vm.previewHistory(entry) },
                    highlighted = highlightOn && entry.timestamp == state.historyFocus,
                    modifier = Modifier.animateItem()
                )
            }
        }
        VerticalScrollHint(listState, Modifier.align(Alignment.CenterEnd))
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(R.string.history_clear_title)) },
            text = { Text(stringResource(R.string.history_clear_confirm, state.history.size)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.clearHistory()
                        confirmClear = false
                    }
                ) { Text(stringResource(R.string.history_clear)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.history_cancel)) }
            }
        )
    }
}

@Composable
private fun HistoryRow(
    entry: HistoryEntry,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
    onCopyLink: () -> Unit,
    onPreview: () -> Unit,
    highlighted: Boolean = false,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .then(
                if (highlighted) {
                    Modifier
                        .border(2.dp, LocalHintColor.current, RoundedCornerShape(16.dp))
                        .clip(RoundedCornerShape(16.dp))
                } else {
                    Modifier
                }
            )
            .clickable(onClick = onOpen),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface.copy(alpha = LocalCardAlpha.current)
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box {
                RemoteImage(
                    url = entry.coverUrl,
                    modifier = Modifier
                        .size(width = 120.dp, height = 68.dp)
                        .clip(RoundedCornerShape(10.dp))
                )
                Surface(
                    color = Color.Black.copy(alpha = 0.6f),
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(4.dp)
                ) {
                    Text(
                        text = if (entry.isImageText) {
                            stringResource(R.string.history_image_text_badge, entry.pageCount)
                        } else {
                            formatDuration(entry.durationSec * 1000L)
                        },
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(4.dp))
                val platformName = if (entry.platform == Platform.GENERIC.id) {
                    stringResource(R.string.image_text_platform_web)
                } else {
                    Platform.fromId(entry.platform).displayName()
                }
                val idLabel = if (entry.isImageText) {
                    stringResource(R.string.history_image_text_label)
                } else {
                    entry.bvid
                }
                Text(
                    text = buildString {
                        if (entry.ownerName.isNotBlank()) {
                            append(entry.ownerName)
                            append(" · ")
                        }
                        append(platformName)
                        append(" · ")
                        append(idLabel)
                        if (!entry.isImageText && entry.pageCount > 1) {
                            append(" · ")
                            append(entry.pageCount)
                            append("P")
                        }
                        if (!entry.isImageText && entry.sizeBytes > 0) {
                            append(" · ")
                            append(formatBytes(entry.sizeBytes))
                        }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = relativeTime(entry.timestamp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(
                onClick = onCopyLink,
                modifier = Modifier.height(32.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
            ) {
                Text(stringResource(R.string.history_copy_link), style = MaterialTheme.typography.labelMedium)
            }
            TextButton(
                onClick = onPreview,
                modifier = Modifier.height(32.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
            ) {
                Text(
                    text = stringResource(
                        if (entry.isImageText) R.string.history_view_image_text
                        else R.string.history_preview_online
                    ),
                    style = MaterialTheme.typography.labelMedium
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            TextButton(
                onClick = onDelete,
                modifier = Modifier.height(32.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
            ) {
                Text(
                    text = stringResource(R.string.history_delete),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

@Composable
private fun EmptyHint(text: String, eggScene: EggScene? = null) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = Icons.Outlined.History,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
            modifier = Modifier.size(40.dp)
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = text,
            modifier = Modifier.textPlateBackground(),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        // C-egg: EggScene.VIDEO_LIST_EMPTY（梗文案挂在已有的空态说明下方，不改原文案）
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

@Composable
private fun relativeTime(ts: Long): String {
    val diff = System.currentTimeMillis() - ts
    return when {
        diff < 60_000L -> stringResource(R.string.app_time_just_now)
        diff < 3_600_000L -> stringResource(R.string.app_time_minutes_ago, (diff / 60_000L).toInt())
        diff < 86_400_000L -> stringResource(R.string.app_time_hours_ago, (diff / 3_600_000L).toInt())
        else -> SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ts))
    }
}

/** 排序键的本地化文案（直接用枚举自带的 labelRes 资源 id）。 */
@Composable
private fun sortLabel(key: HistorySortKey): String = stringResource(key.labelRes)
