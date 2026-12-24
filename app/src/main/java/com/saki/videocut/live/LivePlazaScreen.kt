package com.saki.videocut.live

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.core.animateDpAsState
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.saki.videocut.R
import com.saki.videocut.live.info.platformReferer
import com.saki.videocut.live.m3u.LiveM3uScreen
import com.saki.videocut.live.search.LiveAreaDialog
import com.saki.videocut.live.search.LiveSearchApi
import com.saki.videocut.live.search.LiveSearchBar
import com.saki.videocut.live.search.LiveSearchResults
import com.saki.videocut.live.search.LiveSearchState
import com.saki.videocut.live.source.LiveSource
import com.saki.videocut.live.source.LiveSourceRegistry
import com.saki.videocut.live.source.LiveSourceStore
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
fun LivePlazaScreen(
    auth: LiveAuth = LiveAuth.NONE,
    onPlay: (LiveSession, Int) -> Unit
) {
    var m3uOpen by rememberSaveable { mutableStateOf(false) }
    if (m3uOpen) {
        LiveM3uScreen(auth = auth, onPlay = onPlay, onBack = { m3uOpen = false })
    } else {
        LivePlazaContent(auth = auth, onPlay = onPlay, onOpenM3u = { m3uOpen = true })
    }
}

@Composable
private fun LivePlazaContent(
    auth: LiveAuth,
    onPlay: (LiveSession, Int) -> Unit,
    onOpenM3u: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // 直播源清单存在独立的 SharedPreferences 里（LiveSourceStore）。这里必须同步初始化，
    // 否则首帧会先按“全部启用”的默认值渲染，再闪一下。
    // lint：remember 不能返回 Unit（RememberReturnType），让 init 返回自身即可
    remember(context) { LiveSourceStore.init(context.applicationContext) }
    var sourceRevision by remember { mutableIntStateOf(0) }
    val enabledSources = remember(sourceRevision) { LiveSourceStore.enabledSources() }
    val enabledKeys = remember(enabledSources) { enabledSources.map { it.key }.toSet() }
    // 站内不能播放的源（tier B）默认不从菜单里出现，免得选了才发现只能跳浏览器；
    // 想看它们时在「管理直播源」里打开总开关（LiveSourceStore.visibleSources）。
    val visibleSources = remember(sourceRevision) { LiveSourceStore.visibleSources() }
    val showUnplayable = remember(sourceRevision) { LiveSourceStore.showUnplayable() }

    var platformKey by rememberSaveable { mutableStateOf(LiveSourceRegistry.defaultKey()) }
    var platformMenuOpen by remember { mutableStateOf(false) }
    var sourceManageOpen by remember { mutableStateOf(false) }
    var cards by remember { mutableStateOf<List<LiveCard>>(emptyList()) }
    // OAuth 订阅/关注直播降级时的非阻断提示（只对成功返回第一页的结果生效）。
    var noteRes by remember { mutableStateOf<Int?>(null) }
    var nextPage by remember { mutableIntStateOf(2) }
    var loading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var endReached by remember { mutableStateOf(false) }
    var openingRoomId by remember { mutableStateOf<String?>(null) }
    var refreshToken by remember { mutableIntStateOf(0) }
    var pasteOpen by rememberSaveable { mutableStateOf(false) }

    val platform = remember(platformKey) { LiveSourceRegistry.require(platformKey) }
    // B 档平台的浏览器入口：优先平台首页，没写首页时退回房间页模板（去掉房间号）的样子
    val platformHome = remember(platform) { platform.homeUrl.ifBlank { platform.roomUrl("") } }
    // 能力驱动：不支持列表 / 搜索 / 分区的平台不显示对应入口，避免点了只报不支持
    val canRecommend = remember(platformKey) { platform.playable && LiveCatalog.supportsRecommend(platformKey) }
    val canSearch = remember(platformKey) { LiveSearchApi.supports(platformKey) }
    val canAreas = remember(platformKey) { LiveSearchApi.supportsAreas(platformKey) }

    // 站内搜索：只对当前选中的 A 档源生效；B 档平台不发请求，只提示不支持。
    // searchTarget 由输入框文本和已选分区共同决定，二者任一变化都会让下面的 effect 重跑。
    val search = remember(scope, auth) { LiveSearchState(scope, auth) }
    val searchTarget = search.target()

    // 必须先同步平台，否则换源后的第一次检索还会带着旧平台的过滤条件；
    // search 会随账号凭据重建，所以把 search 也作为 key，避免登录后新实例的 platformKey 还是空串。
    LaunchedEffect(platformKey, search) { search.syncPlatform(platformKey) }

    LaunchedEffect(platformKey, searchTarget, search.reloadToken) {
        if (searchTarget == null || !LiveSearchApi.supports(platformKey)) {
            search.clearResults()
            return@LaunchedEffect
        }
        // 内部自己做 320ms 防抖 + 取消上一次请求（分区点击则立即发）
        search.runFirstPage(platformKey, searchTarget)
    }

    // 当前源被停用（管理面板里关掉，或存档里只剩别的源）时，自动回退到第一个启用的源
    LaunchedEffect(visibleSources) {
        if (visibleSources.none { it.key == platformKey }) {
            platformKey = visibleSources.first().key
        }
    }

    fun retry() {
        refreshToken += 1
    }

    // 首屏 / 换平台 / 重试：都回到第一页
    LaunchedEffect(platformKey, refreshToken, auth) {
        cards = emptyList()
        noteRes = null
        nextPage = 2
        failed = false
        endReached = false
        // B 档或只有 PLAY 的平台没有站内列表接口：不发请求，直接把空态交给下面的提示卡
        if (!platform.playable || !canRecommend) {
            loading = false
            return@LaunchedEffect
        }
        loading = true
        val result = fetchPageFull(platformKey, 1, auth)
        loading = false
        result.fold(
            onSuccess = { page ->
                cards = page.cards
                noteRes = page.noteCode?.let { liveErrorRes(it) }
                nextPage = 2
                endReached = page.cards.isEmpty()
            },
            onFailure = { failed = true }
        )
    }

    fun loadMore() {
        if (loading || failed || endReached) return
        if (!platform.playable) return
        val page = nextPage
        val target = platformKey
        loading = true
        scope.launch {
            val result = fetchPage(target, page, auth)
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
                val session = LiveRegistry.load(sourceUrl, auth)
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

    /** B 档平台的播放动作：交给系统浏览器，站内不碰它的私有接口。 */
    fun openInBrowser() {
        val target = platformHome
        if (target.isBlank()) {
            Toast.makeText(context, context.getString(R.string.live_plaza_open_failed), Toast.LENGTH_SHORT).show()
            return
        }
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target)))
        } catch (e: Exception) {
            Toast.makeText(context, context.getString(R.string.live_plaza_open_failed), Toast.LENGTH_SHORT).show()
        }
    }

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
            TextButton(
                onClick = onOpenM3u,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
            ) {
                Text(
                    text = stringResource(R.string.live_m3u_entry),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            SourceSelector(
                current = platform,
                sources = visibleSources,
                expanded = platformMenuOpen,
                onExpandedChange = { platformMenuOpen = it },
                onPick = { picked ->
                    platformMenuOpen = false
                    if (picked.key != platformKey) platformKey = picked.key
                },
                onManage = {
                    platformMenuOpen = false
                    sourceManageOpen = true
                }
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 搜索框占满左侧剩余宽度；平台不支持搜索时留空，避免出现不可用入口
            if (canSearch) {
                LiveSearchBar(
                    state = search,
                    enabled = platform.playable,
                    modifier = Modifier.weight(1f)
                )
            } else {
                Spacer(modifier = Modifier.weight(1f))
            }
            // 分区入口：点开选平台分区，等于按分区浏览；平台没有分区能力时不显示
            if (canAreas) {
                TextButton(
                    onClick = { search.openAreaDialog() },
                    enabled = platform.playable,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = stringResource(R.string.live_search_area),
                        style = MaterialTheme.typography.labelLarge,
                        color = if (platform.playable) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
            }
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

        if (search.areaDialogOpen) {
            LiveAreaDialog(
                state = search,
                platformName = stringResource(platform.nameRes),
                onDismiss = { search.closeAreaDialog() }
            )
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

        if (sourceManageOpen) {
            LiveSourceManageDialog(
                sources = LiveCatalog.platforms,
                enabledKeys = enabledKeys,
                showUnplayable = showUnplayable,
                onToggleShowUnplayable = { show ->
                    LiveSourceStore.setShowUnplayable(show)
                    sourceRevision += 1
                },
                onToggle = { source, enabled ->
                    // setEnabled 返回 false 表示被拦下：不允许把最后一个启用的源也停掉
                    if (!LiveSourceStore.setEnabled(source.key, enabled)) {
                        Toast.makeText(
                            context,
                            context.getString(R.string.live_source_keep_one),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    sourceRevision += 1
                },
                onDismiss = { sourceManageOpen = false }
            )
        }

        Box(modifier = Modifier.fillMaxSize()) {
            when {
                // 搜索激活时整块换成搜索结果；清空输入 / 换平台后自动退回发现页
                search.active -> LiveSearchResults(
                    state = search,
                    onOpen = { open(it) }
                )

                !platform.playable -> TierBNotice(
                    source = platform,
                    onOpenBrowser = { openInBrowser() }
                )

                cards.isEmpty() && failed -> PlazaError(
                    message = stringResource(R.string.live_plaza_error_load),
                    action = stringResource(R.string.live_plaza_retry),
                    onAction = { retry() }
                )

                cards.isEmpty() && loading -> PlazaLoading(
                    text = stringResource(R.string.live_plaza_loading)
                )

                cards.isEmpty() && !canRecommend -> PlazaEmpty(
                    text = stringResource(R.string.live_plaza_no_recommend)
                )

                cards.isEmpty() -> PlazaEmpty(text = stringResource(R.string.live_plaza_empty))

                else -> LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    val note = noteRes
                    if (note != null) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Text(
                                text = stringResource(note),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 4.dp, vertical = 2.dp)
                            )
                        }
                    }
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

/** 平台封面：统一 24dp + 小圆角。纯装饰（平台名就在右边），读屏不必再念一遍。 */
@Composable
private fun SourceCover(source: LiveSource) {
    Image(
        painter = painterResource(source.coverRes),
        contentDescription = null,
        modifier = Modifier
            .size(24.dp)
            .clip(RoundedCornerShape(6.dp))
    )
}

@Composable
private fun SourceSelector(
    current: LiveSource,
    sources: List<LiveSource>,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onPick: (LiveSource) -> Unit,
    onManage: () -> Unit
) {
    var showAll by remember { mutableStateOf(false) }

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
                text = stringResource(R.string.live_plaza_source_label, stringResource(current.nameRes)),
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

    if (!expanded) return

    // 与链接提取页的平台选择保持一致：底部弹窗 + 可滚动列表，不再用会占大半屏的下拉菜单。
    // 默认只列常用平台；当前源即使不在常用列表里也保留，避免打开面板看不到自己在用什么。
    val visible = if (showAll) {
        sources
    } else {
        sources.filter { it.key == current.key || LiveSourceRegistry.isFeatured(it.key) }
    }

    ModalBottomSheet(
        onDismissRequest = { onExpandedChange(false) },
        sheetState = rememberModalBottomSheetState()
    ) {
        Text(
            text = stringResource(R.string.live_source_picker_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 20.dp)
        )
        Spacer(modifier = Modifier.height(4.dp))
        LazyColumn(modifier = Modifier.heightIn(max = 400.dp)) {
            items(count = visible.size, key = { index -> visible[index].key }) { index ->
                val item = visible[index]
                SourcePickerRow(
                    source = item,
                    selected = item.key == current.key,
                    onClick = {
                        onPick(item)
                        onExpandedChange(false)
                    }
                )
            }
        }
        HorizontalDivider(
            modifier = Modifier.padding(vertical = 4.dp),
            color = MaterialTheme.colorScheme.outlineVariant
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = { showAll = !showAll }) {
                Text(
                    text = stringResource(
                        if (showAll) R.string.live_source_show_featured else R.string.live_source_show_all
                    )
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            TextButton(
                onClick = {
                    onExpandedChange(false)
                    onManage()
                }
            ) {
                Text(text = stringResource(R.string.live_source_menu_manage))
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
    }
}

@Composable
private fun SourcePickerRow(
    source: LiveSource,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SourceCover(source)
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = if (source.playable) {
                stringResource(source.nameRes)
            } else {
                stringResource(source.nameRes) + " · " + stringResource(R.string.live_source_tier_b_tag)
            },
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            modifier = Modifier.weight(1f)
        )
        if (selected) {
            Icon(
                imageVector = Icons.Filled.Check,
                contentDescription = stringResource(R.string.live_source_selected),
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

/* ------------------------------------------------------------ 直播源管理 */

/**
 * 直播源管理弹窗。
 *
 * 2026-12-10 重写（主人 m07401：开关点了没用、看不出是哪个平台、界面没法看）。三个根因：
 * 1. 原来把 34 个平台直接塞进 AlertDialog 的 text 槽，没有滚动容器，内容溢出到弹窗外；
 * 2. Switch 完全依赖主题色，主人换过主题后选中和未选中几乎分不出来；
 * 3. 开关状态只由父级传进来的 Set 决定，点下去要等重组，看起来像没反应。
 * 现在：自绘 TogglePill（色值全取自 colorScheme）、LazyColumn 限高滚动、弹窗内本地状态先变再回写存储。
 */
@Composable
private fun LiveSourceManageDialog(
    sources: List<LiveSource>,
    enabledKeys: Set<String>,
    showUnplayable: Boolean,
    onToggleShowUnplayable: (Boolean) -> Unit,
    onToggle: (LiveSource, Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    var localEnabled by remember { mutableStateOf(enabledKeys) }
    var localShowUnplayable by remember { mutableStateOf(showUnplayable) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .padding(vertical = 24.dp)
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 8.dp, top = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.live_source_manage_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onDismiss) {
                        Text(text = stringResource(R.string.live_source_manage_close))
                    }
                }
                Text(
                    text = stringResource(R.string.live_source_manage_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp)
                )
                Spacer(modifier = Modifier.height(6.dp))
                LiveSourceToggleRow(
                    title = stringResource(R.string.live_source_show_unplayable),
                    subtitle = stringResource(
                        R.string.live_source_show_unplayable_desc,
                        sources.count { !it.playable }
                    ),
                    checked = localShowUnplayable,
                    onClick = {
                        val next = !localShowUnplayable
                        localShowUnplayable = next
                        onToggleShowUnplayable(next)
                    }
                )
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                )
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp)
                ) {
                    items(count = sources.size, key = { index -> sources[index].key }) { index ->
                        val source = sources[index]
                        val checked = source.key in localEnabled
                        LiveSourceToggleRow(
                            leading = { SourceCover(source) },
                            title = stringResource(source.nameRes),
                            subtitle = if (source.playable) {
                                source.key
                            } else {
                                source.key + " · " + stringResource(R.string.live_source_tier_b_tag)
                            },
                            checked = checked,
                            onClick = {
                                val next = !checked
                                localEnabled = if (next) localEnabled + source.key
                                else localEnabled - source.key
                                onToggle(source, next)
                                // 被「至少保留一个」拦下时回滚本地状态，界面和真实存储保持一致
                                if (LiveSourceStore.isEnabled(source.key) != next) {
                                    localEnabled = if (next) localEnabled - source.key
                                    else localEnabled + source.key
                                }
                            }
                        )
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }
}

/** 一行「标题 + 副标题 + 自绘开关」，整行可点 */
@Composable
private fun LiveSourceToggleRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onClick: () -> Unit,
    leading: (@Composable () -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (leading != null) {
            leading()
            Spacer(modifier = Modifier.width(12.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
        }
        Spacer(modifier = Modifier.width(10.dp))
        LiveSourceTogglePill(checked = checked)
    }
}

/** 自绘开关：不依赖 Material3 Switch 的主题色，主人换主题也不会看不清 */
@Composable
private fun LiveSourceTogglePill(checked: Boolean) {
    val trackColor = if (checked) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val thumbColor = if (checked) {
        MaterialTheme.colorScheme.onPrimary
    } else {
        MaterialTheme.colorScheme.outline
    }
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 23.dp else 3.dp,
        label = "liveSourceToggleThumb"
    )
    Box(
        modifier = Modifier
            .width(44.dp)
            .height(24.dp)
            .clip(RoundedCornerShape(50))
            .background(trackColor)
    ) {
        Box(
            modifier = Modifier
                .offset(x = thumbOffset, y = 3.dp)
                .size(18.dp)
                .clip(CircleShape)
                .background(thumbColor)
        )
    }
}
/* ---------------------------------------------------------------- 卡片 */

@Composable
internal fun LivePlazaCard(card: LiveCard, onClick: () -> Unit) {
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
                    targetPx = 480,
                    referer = platformReferer(card.platform)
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
                    lowMemory = false,
                    referer = platformReferer(card.platform)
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
internal fun PlazaFooter(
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
internal fun PlazaLoading(text: String) {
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
internal fun PlazaEmpty(text: String) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
internal fun PlazaError(message: String, action: String, onAction: () -> Unit) {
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

/**
 * B 档平台（没有免登录的站内播放链路）的占位卡。
 *
 * 这里一个请求都不发：宁可空着说明，也不去拉别家平台的列表冒充本平台内容。
 */
@Composable
private fun TierBNotice(source: LiveSource, onOpenBrowser: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Image(
            painter = painterResource(source.coverRes),
            contentDescription = null,
            modifier = Modifier
                .size(56.dp)
                .clip(RoundedCornerShape(14.dp))
        )
        Spacer(modifier = Modifier.height(14.dp))
        Text(
            text = stringResource(R.string.live_source_tier_b_title, stringResource(source.nameRes)),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = stringResource(R.string.live_source_tier_b_notice),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(16.dp))
        Surface(
            onClick = onOpenBrowser,
            shape = RoundedCornerShape(50),
            color = MaterialTheme.colorScheme.primaryContainer
        ) {
            Text(
                text = stringResource(R.string.live_source_open_browser),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 9.dp)
            )
        }
    }
}

/* ---------------------------------------------------------------- 数据 */

private suspend fun fetchPage(
    platform: String,
    page: Int,
    auth: LiveAuth
): Result<List<LiveCard>> = try {
    Result.success(LiveCatalog.load(platform, page, auth))
} catch (e: CancellationException) {
    throw e
} catch (e: Throwable) {
    Result.failure(e)
}

private suspend fun fetchPageFull(
    platform: String,
    page: Int,
    auth: LiveAuth
): Result<com.saki.videocut.live.LivePage> = try {
    Result.success(LiveCatalog.loadPage(platform, page, auth))
} catch (e: CancellationException) {
    throw e
} catch (e: Throwable) {
    Result.failure(e)
}
