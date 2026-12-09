package com.saki.videocut.ui

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Subtitles
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.saki.videocut.AppViewModel
import com.saki.videocut.HistoryEntry
import com.saki.videocut.Tab
import com.saki.videocut.UiState
import com.saki.videocut.egg.EggLines
import com.saki.videocut.egg.EggScene
import com.saki.videocut.extract.Registry
import com.saki.videocut.model.Platform
import com.saki.videocut.model.VideoInfo
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.saki.videocut.R
import com.saki.videocut.util.ErrorCatalog
import com.saki.videocut.util.ErrorKind
import kotlinx.coroutines.delay

@Composable
fun HomeScreen(state: UiState, vm: AppViewModel, pad: PaddingValues) {
    val listState = rememberLazyListState()
    // LazyColumn 现有 item 顺序：parse(0)、platforms(1)、recent(仅历史非空时才有)、detail
    val detailIndex = if (state.history.isNotEmpty()) 3 else 2
    LaunchedEffect(state.detailFocus, state.info) {
        if (state.detailFocus > 0L && state.info != null) {
            listState.animateScrollToItem(detailIndex)
        }
    }
    Box(modifier = Modifier.fillMaxSize()) {
    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .padding(pad),
        contentPadding = PaddingValues(bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item(key = "parse") {
            ParseCard(state, vm, Modifier.animateItem())
        }
        item(key = "platforms") {
            PlatformsCard(Modifier.animateItem())
        }
        if (state.history.isNotEmpty()) {
            item(key = "recent") {
                RecentCard(state, vm, Modifier.animateItem())
            }
        }
        item(key = "detail") {
            Column(modifier = Modifier.animateContentSize()) {
                Crossfade(targetState = state.info, label = "detail") { info ->
                    if (info != null) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            VideoDetailCard(state, vm, info)
                            if (info.pages.size > 1) {
                                PagesCard(state, vm, info)
                            }
                            if (state.play != null) {
                                QualityCard(state, vm, info)
                            }
                        }
                    } else if (state.history.isEmpty()) {
                        EmptyHint()
                    }
                }
            }
        }
    }
        VerticalScrollHint(listState, Modifier.align(Alignment.CenterEnd))
        SubtitleDialog(state, vm)
    }
}

/* ---------------- 解析 ---------------- */

// C-egg: 链接过长阈值（仅 UI 侧提示，不拦截解析）
private const val EggLinkMaxLength = 2048

// C-egg: 粘贴为空提示的停留时长
private const val EggPasteHintMs = 3_000L

/** 空白输入框的占位文案：进入页面随机一条，清空后再换一条（不含 emoji）。 */
private val ParseHints = listOf(
    R.string.home_parse_hint_1,
    R.string.home_parse_hint_2,
    R.string.home_parse_hint_3,
    R.string.home_parse_hint_4,
    R.string.home_parse_hint_5,
    R.string.home_parse_hint_6
)

@Composable
private fun ParseCard(state: UiState, vm: AppViewModel, modifier: Modifier = Modifier) {
    val clipboard = LocalClipboardManager.current
    val focus = LocalFocusManager.current
    val busy = state.task != null
    var pickerOpen by remember { mutableStateOf(false) }
    // 占位文案轮换：进入页面随机一条；只有「从有内容变成空」时才换，避免首帧闪烁
    var hintIndex by remember { mutableStateOf(kotlin.random.Random.nextInt(ParseHints.size)) }
    var hadInput by remember { mutableStateOf(false) }
    LaunchedEffect(state.input) {
        val empty = state.input.isEmpty()
        if (empty && hadInput) {
            hintIndex = (hintIndex + 1 + kotlin.random.Random.nextInt(ParseHints.size - 1)) % ParseHints.size
        }
        hadInput = !empty
    }
    // C-egg: EggScene.PASTE_EMPTY —— 点了粘贴但剪贴板为空时的一次性提示（3 秒后自动消失）
    var pasteEmptyHint by remember { mutableStateOf(false) }
    LaunchedEffect(pasteEmptyHint) {
        if (pasteEmptyHint) {
            delay(EggPasteHintMs)
            pasteEmptyHint = false
        }
    }
    // C-egg: EggScene.LOADING / PASTE_EMPTY / LINK_TOO_LONG —— 单槽互斥，保证同屏最多一条梗
    val eggScene = when {
        state.input.length > EggLinkMaxLength -> EggScene.LINK_TOO_LONG
        pasteEmptyHint -> EggScene.PASTE_EMPTY
        busy -> EggScene.LOADING
        else -> null
    }
    val hintPlatform = if (state.platformHint.isBlank()) null else Platform.fromId(state.platformHint)
    SectionCard(title = stringResource(R.string.home_paste_link_title), modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .clickable(onClick = { pickerOpen = true }),
                contentAlignment = Alignment.Center
            ) {
                if (hintPlatform == null) {
                    Icon(
                        imageVector = Icons.Outlined.Public,
                        contentDescription = stringResource(R.string.home_select_platform),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(22.dp)
                    )
                } else {
                    PlatformBadge(platform = hintPlatform, size = 30.dp)
                }
            }
            OutlinedTextField(
                value = state.input,
                onValueChange = { vm.setInput(it) },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                placeholder = { Text(stringResource(ParseHints[hintIndex])) },
                trailingIcon = {
                    if (state.input.isNotEmpty()) {
                        IconButton(onClick = { vm.setInput("") }) {
                            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.home_clear))
                        }
                    }
                },
                // C-egg: EggScene.LINK_TOO_LONG 同时高亮输入框
                isError = eggScene == EggScene.LINK_TOO_LONG,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = {
                        focus.clearFocus()
                        vm.parse()
                    },
                    onDone = {
                        focus.clearFocus()
                        vm.parse()
                    }
                ),
                modifier = Modifier.weight(1f)
            )
        }
        if (hintPlatform != null) {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.home_platform_hint, hintPlatform.displayName()),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (eggScene != null) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = stringResource(EggLines.textRes(eggScene)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.8f)
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = {
                    // C-egg: EggScene.PASTE_EMPTY —— 剪贴板没东西时才出梗，正常粘贴不出
                    val pasted = clipboard.getText()?.text?.trim()
                    if (pasted.isNullOrEmpty()) {
                        pasteEmptyHint = true
                    } else {
                        pasteEmptyHint = false
                        vm.setInput(pasted)
                    }
                },
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = Icons.Default.ContentPaste,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(stringResource(R.string.home_paste))
            }
            Button(
                onClick = {
                    focus.clearFocus()
                    vm.parse()
                },
                enabled = !busy,
                modifier = Modifier.weight(1f)
            ) {
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = LocalContentColor.current
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                }
                Text(stringResource(R.string.home_parse))
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = stringResource(R.string.home_bili_hint),
            modifier = Modifier.textPlateBackground(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.home_overseas_hint),
            modifier = Modifier.textPlateBackground(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    if (pickerOpen) {
        PlatformPickerSheet(
            selectedId = state.platformHint,
            onPick = { id ->
                vm.setPlatformHint(id)
                pickerOpen = false
            },
            onDismiss = { pickerOpen = false }
        )
    }
}

/* ---------------- 支持的平台 ---------------- */

/** 首页气泡里显示的平台名，个别平台用更常见的叫法。 */
@Composable
private fun platformChipName(platform: Platform): String = when (platform) {
    Platform.BILI -> stringResource(R.string.app_platform_bili_short)
    Platform.TWITTER -> stringResource(R.string.app_platform_twitter)
    else -> platform.displayName()
}

/** 首页平台顺序：前 6 个固定（B 站 / 快手 / 抖音 / YouTube / Instagram / X），其余按注册表顺序去重追加。 */
private fun homePlatforms(): List<Platform> {
    val head = listOf(
        Platform.BILI,
        Platform.KUAISHOU,
        Platform.DOUYIN,
        Platform.YOUTUBE,
        Platform.INSTAGRAM,
        Platform.TWITTER
    )
    val rest = Registry.SPECIFIC.map { it.platform }.filter { it !in head }
    return (head + rest).distinct()
}

/** 收起态预览的平台数量：前 6 个必须露出，再多给 3 个国内常用的，不至于太挤。 */
private const val PLATFORM_PREVIEW_COUNT = 9

@Composable
private fun PlatformsCard(modifier: Modifier = Modifier) {
    var expanded by remember { mutableStateOf(false) }
    val platforms = remember { homePlatforms() }
    val arrow by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(260),
        label = "platformArrow"
    )
    BoxWithConstraints(modifier = modifier) {
        // 预览数量随可用宽度自适应：手机 9 个，宽度更大时多露出一些
        val previewCount = when {
            maxWidth >= 840.dp -> platforms.size
            maxWidth >= 600.dp -> 14
            else -> PLATFORM_PREVIEW_COUNT
        }
        val preview = platforms.take(previewCount)
        val rest = platforms.drop(previewCount)
        SectionCard(title = "") {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.home_supported_platforms),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = { expanded = !expanded }) {
                Text(stringResource(if (expanded) R.string.home_collapse else R.string.home_expand_all))
                Spacer(modifier = Modifier.width(2.dp))
                Icon(
                    imageVector = Icons.Default.ExpandMore,
                    contentDescription = null,
                    modifier = Modifier
                        .size(18.dp)
                        .rotate(arrow)
                )
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        // 收起态：固定露出预览里的平台
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            preview.forEach { platform -> PlatformChip(platform) }
        }
        // 展开态：其余平台带高度与淡入淡出过渡
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(animationSpec = tween(260)) + fadeIn(animationSpec = tween(220)),
            exit = shrinkVertically(animationSpec = tween(220)) + fadeOut(animationSpec = tween(140))
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Spacer(modifier = Modifier.height(8.dp))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    rest.forEach { platform -> PlatformChip(platform) }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.home_generic_fallback),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
    }

}

/** 扁平气泡：平台图标 + 名称。 */
@Composable
private fun PlatformChip(platform: Platform, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        PlatformBadge(platform = platform, size = 18.dp)
        Text(
            text = platformChipName(platform),
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1
        )
    }
}

/* ---------------- 平台选择 ---------------- */

@Composable
private fun PlatformPickerSheet(
    selectedId: String,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val platforms = remember { Registry.SPECIFIC.map { it.platform }.distinct() }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState()
    ) {
        Text(
            text = stringResource(R.string.home_select_platform),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 20.dp)
        )
        Spacer(modifier = Modifier.height(8.dp))
        LazyColumn(modifier = Modifier.heightIn(max = 400.dp)) {
            item(key = "auto") {
                PlatformPickerRow(
                    platform = null,
                    selected = selectedId.isBlank(),
                    onClick = { onPick("") }
                )
            }
            items(
                items = platforms,
                key = { it.id }
            ) { platform ->
                PlatformPickerRow(
                    platform = platform,
                    selected = platform.id == selectedId,
                    onClick = { onPick(platform.id) }
                )
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
    }
}

@Composable
private fun PlatformPickerRow(platform: Platform?, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (platform == null) {
            Icon(
                imageVector = Icons.Outlined.Public,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        } else {
            PlatformBadge(platform = platform, size = 20.dp)
        }
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = platform?.label ?: stringResource(R.string.home_auto_detect),
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.weight(1f)
        )
        if (selected) {
            Icon(
                imageVector = Icons.Default.Check,
                contentDescription = stringResource(R.string.home_selected),
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

/* ---------------- 最近解析 ---------------- */

@Composable
private fun RecentCard(state: UiState, vm: AppViewModel, modifier: Modifier = Modifier) {
    SectionCard(title = "", modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.home_recent),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = { vm.setTab(Tab.HISTORY) }) { Text(stringResource(R.string.home_all)) }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            state.history.take(8).forEach { entry ->
                RecentItem(entry = entry, onClick = { vm.openRecent(entry) })
            }
        }
    }
}

@Composable
private fun RecentItem(entry: HistoryEntry, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .width(96.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
    ) {
        RemoteImage(
            url = entry.coverUrl,
            modifier = Modifier
                .size(width = 96.dp, height = 54.dp)
                .clip(RoundedCornerShape(10.dp)),
            maxWidth = 320
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = entry.title,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/* ---------------- 空状态 ---------------- */

@Composable
private fun EmptyHint() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 56.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = Icons.Outlined.VideoLibrary,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
            modifier = Modifier.size(48.dp)
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = stringResource(R.string.home_empty_hint),
            modifier = Modifier.textPlateBackground(),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
    }
}

/* ---------------- 视频详情 ---------------- */

@Composable
private fun VideoDetailCard(state: UiState, vm: AppViewModel, info: VideoInfo) {
    val ready = state.play != null
    SectionCard(title = stringResource(R.string.home_video_detail), modifier = Modifier.animateContentSize()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(14.dp))
        ) {
            RemoteImage(
                url = info.coverUrl,
                modifier = Modifier.fillMaxSize(),
                maxWidth = 960
            )
            if (info.pages.size > 1) {
                CornerBadge(
                    text = stringResource(R.string.home_pages_count, info.pages.size),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp)
                )
            }
            CornerBadge(
                text = formatDuration(info.durationSec * 1000L),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(8.dp)
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = info.title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            PlatformBadge(platform = info.platform, size = 16.dp)
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = info.ownerName + " · " + info.platform.displayName() + " · " + info.displayId,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(modifier = Modifier.height(12.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilledTonalButton(
                onClick = { vm.previewOnline() },
                enabled = ready,
                contentPadding = PaddingValues(horizontal = 4.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text(stringResource(R.string.home_preview_online), style = MaterialTheme.typography.labelLarge, maxLines = 1)
            }
            Button(
                onClick = { vm.downloadCurrent() },
                enabled = ready,
                contentPadding = PaddingValues(horizontal = 4.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text(stringResource(R.string.home_download_mp4), style = MaterialTheme.typography.labelLarge, maxLines = 1)
            }
            OutlinedButton(
                onClick = { vm.downloadCover() },
                contentPadding = PaddingValues(horizontal = 4.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text(stringResource(R.string.home_download_cover), style = MaterialTheme.typography.labelLarge, maxLines = 1)
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        OutlinedButton(
            onClick = { vm.openSubtitles() },
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(
                imageVector = Icons.Outlined.Subtitles,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(stringResource(R.string.home_extract_subtitles), style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}

@Composable
private fun CornerBadge(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(Color.Black.copy(alpha = 0.62f))
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(
            text = text,
            color = Color.White,
            style = MaterialTheme.typography.labelSmall
        )
    }
}

/* ---------------- 分P ---------------- */

@Composable
private fun PagesCard(state: UiState, vm: AppViewModel, info: VideoInfo) {
    val picked = remember(info) { mutableStateListOf<Int>() }
    val allPicked = info.pages.isNotEmpty() && picked.size == info.pages.size
    SectionCard(title = stringResource(R.string.home_pages_title), modifier = Modifier.animateContentSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            info.pages.forEachIndexed { index, page ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FilterChip(
                        selected = index == state.pageIndex,
                        onClick = { vm.selectPage(index) },
                        label = {
                            Text(
                                text = "P" + page.page + " " + page.part,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    )
                    Checkbox(
                        checked = picked.contains(index),
                        onCheckedChange = { on ->
                            if (on) {
                                if (!picked.contains(index)) picked.add(index)
                            } else {
                                picked.remove(index)
                            }
                        }
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = {
                picked.clear()
                if (!allPicked) info.pages.indices.forEach { picked.add(it) }
            }) {
                Text(stringResource(if (allPicked) R.string.home_deselect_all else R.string.home_select_all))
            }
            Spacer(modifier = Modifier.weight(1f))
            Button(
                onClick = { vm.downloadPages(picked.toList()) },
                enabled = picked.isNotEmpty() && state.task == null
            ) {
                Text(stringResource(R.string.home_download_selected, picked.size))
            }
        }
        Text(
            text = stringResource(R.string.home_pages_hint),
            modifier = Modifier.textPlateBackground(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/* ---------------- 清晰度 ---------------- */

@Composable
private fun QualityCard(state: UiState, vm: AppViewModel, info: VideoInfo) {
    val options = state.play?.qualityOptions.orEmpty()
    val hasLocked = options.any { it.needLogin && state.sessdata.isBlank() }
    var showGuide by remember { mutableStateOf(false) }
    SectionCard(title = stringResource(R.string.home_quality_title), modifier = Modifier.animateContentSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            options.forEach { option ->
                val locked = option.needLogin && state.sessdata.isBlank()
                // 置灰的清晰度仍然可点：点了就弹出去「我的」填 SESSDATA 的引导
                Box(
                    modifier = if (locked) Modifier.clickable { showGuide = true } else Modifier
                ) {
                    FilterChip(
                        selected = option.qn == state.selectedQn,
                        onClick = { vm.selectQuality(option.qn) },
                        enabled = !locked,
                        label = {
                            Text(
                                text = if (locked) stringResource(R.string.home_quality_login_required, option.label) else option.label,
                                maxLines = 1
                            )
                        }
                    )
                }
            }
        }
        val stream = state.play?.streamFor(state.selectedQn)
        if (stream != null) {
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.home_estimated_size, stream.label, formatBytes(stream.estimatedBytes(info.durationSec))),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (hasLocked) {
            Spacer(modifier = Modifier.height(4.dp))
            val context = LocalContext.current
            ErrorBar(
                info = ErrorCatalog.fromKind(
                    context,
                    ErrorKind.SESSDATA_MISSING,
                    ErrorCatalog.SOURCE_PARSE,
                    ErrorCatalog.stageLabel(context, R.string.error_stage_parse)
                ),
                onClick = { showGuide = true }
            )
        }
    }
    if (showGuide) {
        SessdataGuideDialog(
            onDismiss = { showGuide = false },
            onGoFill = {
                showGuide = false
                // 1.8.1：顶栏「我的」已并入底栏「设置」，这里改为打开「关于与鸣谢」页（设置页里同一个入口）
                vm.openProfile()
            }
        )
    }
}
