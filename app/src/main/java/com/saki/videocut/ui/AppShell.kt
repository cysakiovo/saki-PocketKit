package com.saki.videocut.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.saki.videocut.AppViewModel
import com.saki.videocut.Screen
import com.saki.videocut.TaskKind
import com.saki.videocut.UiState
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.res.stringResource
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.systemBars
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.saki.videocut.mode.AppMode
import com.saki.videocut.mode.ModeEnv
import com.saki.videocut.filemode.download.DownloadQueue
import com.saki.videocut.mode.ModeHosts
import com.saki.videocut.mode.ModeSpec
import com.saki.videocut.mode.ModeSpecs
import com.saki.videocut.R

/**
 * 应用骨架：背景层之上放导航（底部栏 / 可收起侧边栏）+ 页面容器。
 * 播放页与编辑页是全屏页，返回时回到当前 Tab。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppShell(state: UiState, vm: AppViewModel, allowStartupDialogs: Boolean = true) {
    val snackbar = remember { SnackbarHostState() }
    val snackbarScope = rememberCoroutineScope()
    // 提示统一在骨架最顶层弹出：任何页面（首页 / 设置 / 个性化 / 播放 / 编辑 / 增强）触发的提示都在当前页可见，
    // 不会出现「子页面触发、回到首页才看到」或者提示被吞掉的情况。
    LaunchedEffect(state.message) {
        val m = state.message
        if (!m.isNullOrBlank()) {
            // 先清状态再弹：清状态会让本 LaunchedEffect 的 key 变化并取消自身，
            // 所以真正的 showSnackbar 交给不受 key 影响的 scope，避免提示被取消。
            vm.clearMessage()
            snackbarScope.launch {
                snackbar.currentSnackbarData?.dismiss()
                snackbar.showSnackbar(m)
            }
        }
    }
    BackHandler(enabled = state.screen != Screen.Home) { vm.goHome() }

    // 个性化页预热：首页稳定后（约 600ms）在后台把进入个性化页要用的重资源提前热好；
    // 个性化页的滚动状态也在这一层提前建好，点「个性化」那一帧不再集中创建。
    val appContext = LocalContext.current.applicationContext
    val personalizeWarm = rememberPersonalizeWarmState()
    // 文件模式的后台下载数：顶栏角标要跨模式可见，所以在这里订阅队列，
    // 而不是在文件模式宿主里（宿主切走就被 dispose 了，后台任务仍在跑）。
    val downloadTasks by DownloadQueue.tasks.collectAsState()
    val activeDownloads = remember(downloadTasks) { downloadTasks.count { it.isActive } }
    LaunchedEffect(activeDownloads) { vm.setFileDownloads(activeDownloads) }
    LaunchedEffect(Unit) {
        delay(600)
        PersonalizePrewarm.warmOnce(appContext, vm.state.value.appearance)
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        // 横屏手机：宽明显大于高且高度吃紧，用宽高比判断而不是写死尺寸
        val landscape = maxWidth > maxHeight * 1.15f && maxHeight < 480.dp
        // 宽屏或横屏都走侧边栏；横屏时自动收起侧栏，把宽度留给内容（顶栏保留，否则模式切不了）
        val useRail = maxWidth >= 600.dp || landscape || state.appearance.navStyle == 1
        LaunchedEffect(landscape) {
            if (landscape && useRail && !state.railCollapsed) vm.toggleRail()
        }
        val shellWidth = maxWidth
        when (val s = state.screen) {
            // 首页 / 个性化 / 设置共用一次共享轴过渡：设置页原来硬切，新页首帧直接顶掉旧页，观感生硬
            is Screen.Home, is Screen.Personalize, is Screen.Settings, is Screen.Account,
            is Screen.Profile -> AnimatedContent(
                targetState = s,
                transitionSpec = {
                    // 共享轴 X：前进时新页从右侧小位移淡入、旧页向左淡出；返回时方向相反。
                    // 入场先滑入、淡入略延后；出场位移更快，但淡出保留到新页开始淡入之后，
                    // 避免旧页提前消失露出背景；SizeTransform(clip = false) 防止首帧尺寸抖动时被裁切。
                    val shift: (Int) -> Int = { it / 5 }
                    // Compose 1.7.5 已移除 ContentTransform.using，改用公开构造函数指定 SizeTransform(clip = false)
                    // 首页 → 个性化 / 设置算前进（新页从右侧进），返回首页算后退（方向相反）
                    val depth: (Screen) -> Int = { scr ->
                        when (scr) {
                            is Screen.Home -> 0
                            is Screen.Personalize, is Screen.Settings, is Screen.Account,
                            is Screen.Profile -> 1
                            else -> 2
                        }
                    }
                    if (depth(targetState) > depth(initialState)) {
                        ContentTransform(
                            slideInHorizontally(tween(320)) { shift(it) } + fadeIn(tween(240, delayMillis = 90)),
                            slideOutHorizontally(tween(220)) { -shift(it) } + fadeOut(tween(160)),
                            0f,
                            SizeTransform(clip = false)
                        )
                    } else {
                        ContentTransform(
                            slideInHorizontally(tween(320)) { -shift(it) } + fadeIn(tween(240, delayMillis = 90)),
                            slideOutHorizontally(tween(220)) { shift(it) } + fadeOut(tween(160)),
                            0f,
                            SizeTransform(clip = false)
                        )
                    }
                },
                label = "homePersonalizeSettings"
            ) { target ->
                when (target) {
                    is Screen.Personalize -> PersonalizeScreen(state, vm, personalizeWarm)
                    is Screen.Settings -> SettingsScreen(state, vm)
                    // 账号管理页：设置页第二项进入，凭证的唯一管理入口（v1.9.0）
                    is Screen.Account -> AccountScreen(state, vm)
                    // 「我的」页：顶栏入口打开的子页，自带滚动容器。顶部由 ProfileTopBar 负责，
                    // 这里只补底部系统栏内边距，避免和自绘顶栏叠出双份留白
                    is Screen.Profile -> Column(modifier = Modifier.fillMaxSize()) {
                        ProfileTopBar(state, vm)
                        ProfileScreen(
                            state = state,
                            vm = vm,
                            pad = PaddingValues(
                                bottom = WindowInsets.systemBars.asPaddingValues().calculateBottomPadding()
                            )
                        )
                    }
                    else -> Row(modifier = Modifier.fillMaxSize()) {
                        if (useRail) {
                            SideRail(state, vm, landscape, shellWidth)
                            // 侧边栏与页面内容之间的提示色分隔线
                            Box(
                                modifier = Modifier
                                    .width(1.dp)
                                    .fillMaxHeight()
                                    .background(LocalHintColor.current)
                            )
                        }
                        // 顶栏永远保留：它是四个模式的唯一入口（侧栏只含当前模式的三个底栏项）。
                        // 以前横屏把顶栏一起隐藏，横屏下就再也切不了模式了。
                        TabScaffold(
                            state = state,
                            vm = vm,
                            modifier = Modifier.weight(1f),
                            showBottomBar = !useRail,
                            showTopBar = true
                        )
                    }
                }
            }
            // 三个全屏页共用一次交叉淡入淡出：原来硬切会让新页首帧直接顶掉旧页，观感生硬
            is Screen.Player, is Screen.Editor, is Screen.Enhance -> AnimatedContent(
                targetState = s,
                transitionSpec = {
                    fadeIn(tween(220)) togetherWith fadeOut(tween(160))
                },
                label = "fullScreen"
            ) { target ->
                when (target) {
                    is Screen.Player -> PlayerScreen(target.source, state, vm)
                    is Screen.Editor -> EditorScreen(target.file, state, vm)
                    is Screen.Enhance -> EnhanceScreen(target.file, state, vm)
                    else -> Unit
                }
            }
        }
        // 后台任务悬浮窗：任务收进后台后浮在所有页面之上，可拖拽、点按恢复、长按取消
        val runningTask = state.task
        if (runningTask != null && state.taskMinimized) {
            val kindLabel = stringResource(
                when (runningTask.kind) {
                    TaskKind.DOWNLOAD -> R.string.task_kind_download
                    TaskKind.PARSE -> R.string.task_kind_parse
                    TaskKind.ENHANCE -> R.string.task_kind_enhance
                    TaskKind.EXPORT -> R.string.task_kind_export
                    TaskKind.IMPORT -> R.string.task_kind_import
                    TaskKind.OTHER -> R.string.task_kind_other
                }
            )
            TaskFloat(
                kindLabel = kindLabel,
                fraction = runningTask.fraction,
                snapToEdge = state.taskFloatSnap,
                onExpand = { vm.restoreTask() },
                onCancel = { vm.cancelTask() }
            )
        }
        // 提示层：SnackbarHost 挂在骨架最顶层，首页 / 设置 / 个性化 / 全屏页都能看到提示
        // 离开补帧页后的补帧通知：失败只在补帧页显示，这里给一条回到补帧页的入口
        val enhanceOffPage = state.screen !is Screen.Enhance && state.enhanceFile != null &&
            (state.enhanceNotice || state.enhanceError != null)
        if (enhanceOffPage) {
            EnhanceOffPageBar(
                text = if (state.enhanceError != null) stringResource(R.string.enhance_offpage_failed)
                else stringResource(R.string.enhance_offpage_view),
                onClick = { vm.returnToEnhance() },
                modifier = Modifier.align(Alignment.TopCenter)
            )
        }
        SnackbarHost(
            hostState = snackbar,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = if (state.screen is Screen.Home && !useRail) 96.dp else 16.dp)
        )
        // 弹窗层：安全声明（首次）→ 公告 → 应用内更新
        // 全屏页（播放 / 编辑 / 增强）期间不打断用户，回到普通页面再弹
        val onTabPage = state.screen is Screen.Home ||
            state.screen is Screen.Personalize ||
            state.screen is Screen.Settings ||
            state.screen is Screen.Account
        // 启动类弹窗（安全声明 / 公告 / 应用内更新）必须等开屏动画放行后再创建；
        // AlertDialog 是独立窗口，提前组合会直接盖在开屏上。
        if (allowStartupDialogs) {
            if (state.securityOpen && onTabPage) SecurityDialog(onDismiss = { vm.dismissSecurity() })
            if (state.noticeOpen && !state.securityOpen && onTabPage) {
                NoticeDialog(
                    onDismiss = { vm.dismissNotice(false) },
                    onConfirm = { dontShowToday -> vm.dismissNotice(dontShowToday) }
                )
            }
            if (state.update.dialogOpen && (onTabPage || state.update.error != null)) UpdateDialog(state, vm)
        }
        state.taskConflict?.let { conflict ->
            TaskConflictDialog(
                conflict = conflict,
                onConfirm = { vm.confirmTaskConflict() },
                onDismiss = { vm.dismissTaskConflict() }
            )
        }
        state.error?.let { info ->
            ErrorDialog(
                info = info,
                onDismiss = { vm.dismissError() },
                onCopyGroup = { vm.copyFeedbackGroup() },
                onKernelRetry = if (state.kernel.retryAvailable) ({ vm.updateKernelAndRetry() }) else null,
                kernelRetryBusy = state.kernel.retryBusy
            )
        }
    }
}

/** 补帧离页提示条：点一下回到补帧页 */
@Composable
private fun EnhanceOffPageBar(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier
            .statusBarsPadding()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .clickable { onClick() },
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.errorContainer
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onErrorContainer,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
        )
    }
}

/* ---------- v1.8.0 多模式骨架（任务 H1）：顶栏 / 模式图标组 / 模式底栏 / 侧边栏 ---------- */

/** 顶栏高度：与 Material3 小尺寸 TopAppBar 对齐，避免内容区上下跳动 */
private val ModeTopBarHeight = 56.dp

/**
 * 自定义顶栏：模式标题 →「我的」入口 → 极淡竖线 → 四模式图标组。
 *
 * 不用 TopAppBar 的原因：右侧要放的是一整组自定义图标卡片（单个圆角半透明 Surface），
 * 不是一两个 action 按钮，TopAppBar 的 actions 槽位排布和分隔线都不好控制。
 */
@Composable
private fun ModeTopBar(state: UiState, vm: AppViewModel, spec: ModeSpec) {
    Surface(color = barSurfaceColor(state.appearance.barAlpha), contentColor = LocalOnBar.current) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(ModeTopBarHeight)
                .padding(start = 16.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // C：连点标题七次触发隐藏彩蛋（两次点击间隔超过 2 秒就重新计数）
            val ctx = LocalContext.current
            var titleTaps by remember { mutableStateOf(0) }
            var titleTapAt by remember { mutableStateOf(0L) }
            // 标题吃掉剩余空间并单行省略：360dp 窄屏下宁可截断，也不缩字号 / 换行 / 挤掉右侧图标组。
            // 外面套一层文字底衬（用户需求 m04806 第 3 条）：自定义背景图透上来时标题不与背景撞色。
            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                TextPlate {
                    Text(
                        text = stringResource(spec.title),
                        modifier = Modifier.clickable {
                            val now = System.currentTimeMillis()
                            titleTaps = if (now - titleTapAt <= 2_000L) titleTaps + 1 else 1
                            titleTapAt = now
                            if (titleTaps >= 7) {
                                titleTaps = 0
                                Toast.makeText(
                                    ctx,
                                    ctx.getString(R.string.egg_hidden_seven_taps),
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        },
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            // 极淡竖线分组：比留白更能说明「右边这组是模式切换」
            Box(
                modifier = Modifier
                    .padding(horizontal = 4.dp)
                    .width(1.dp)
                    .height(20.dp)
                    .background(LocalOnBar.current.copy(alpha = 0.20f))
            )
            ModeIconGroup(state, vm, spec)
        }
    }
}

/**
 * 「我的」页顶栏：返回箭头 + 页标题。
 *
 * ProfileScreen 自身是滚动容器、没有顶栏（原来作为底栏 tab 时不缺入口），
 * 现在改由顶栏按钮打开，必须自带一条返回栏，否则只能靠系统返回键退出。
 */
@Composable
private fun ProfileTopBar(state: UiState, vm: AppViewModel) {
    Surface(color = barSurfaceColor(state.appearance.barAlpha), contentColor = LocalOnBar.current) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .height(ModeTopBarHeight)
                .padding(start = 4.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = { vm.goHome() }) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.personalize_back)
                )
            }
            Text(
                text = stringResource(R.string.app_nav_title_me),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * 四模式图标组：一个圆角半透明卡片里横排四个图标。
 *
 * 底色取 surfaceVariant + 可调的 modeIconAlpha，深浅色主题都自动适配，不写死颜色。
 * 选中用 spec.iconFilled + primary，未选中用 spec.iconOutline + onSurfaceVariant。
 * 长按弹 Toast 显示模式名（只有图形没有文字，需要个补充说明），点按直接切模式。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ModeIconGroup(state: UiState, vm: AppViewModel, current: ModeSpec) {
    val context = LocalContext.current
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = state.appearance.modeIconAlpha)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ModeSpecs.all.forEach { spec ->
                val selected = spec.mode == current.mode
                // C：选中态过渡压到 160ms，切换模式时颜色渐变而不是硬跳
                val tint by animateColorAsState(
                    targetValue = if (selected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    animationSpec = tween(durationMillis = 160),
                    label = "modeIconTint"
                )
                val iconBg by animateColorAsState(
                    targetValue = if (selected) {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                    } else {
                        Color.Transparent
                    },
                    animationSpec = tween(durationMillis = 160),
                    label = "modeIconBg"
                )
                // 文件模式在后台下载时，在文件模式图标上挂数字角标：
                // 顶栏的「我的」入口已让位给底栏「设置」，角标跟着搬到这里，切到别的模式也看得到。
                val fileDownloads = if (spec.mode == AppMode.FILE) state.fileDownloads else 0
                BadgedBox(
                    badge = {
                        if (fileDownloads > 0) {
                            Badge { Text(fileDownloads.coerceAtMost(99).toString()) }
                        }
                    }
                ) {
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(iconBg)
                            // C：补 selected 语义，TalkBack 才能念出「已选中」而不只是图标名
                            .semantics { this.selected = selected }
                            // 用 combinedClickable 而不是 Material 的长按手势：后者要先等长按判定，点按会慢半拍
                            .combinedClickable(
                                onClick = { vm.setMode(spec.mode.id) },
                                onLongClick = {
                                    Toast.makeText(context, context.getString(spec.title), Toast.LENGTH_SHORT).show()
                                }
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painter = painterResource(if (selected) spec.iconFilled else spec.iconOutline),
                            contentDescription = if (fileDownloads > 0) {
                                stringResource(R.string.app_download_in_progress, fileDownloads)
                            } else {
                                stringResource(spec.contentDescription)
                            },
                            tint = tint,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }
}

/**
 * 模式内底栏：只放当前模式的 3 项，选中指示器的滑动逻辑沿用原底部导航。
 */
@Composable
private fun ModeBottomBar(state: UiState, vm: AppViewModel, spec: ModeSpec, tabIndex: Int) {
    val density = LocalDensity.current
    val hint = LocalHintColor.current
    var barTop by remember { mutableStateOf(0f) }
    var iconCenterY by remember { mutableStateOf(-1f) }
    NavigationBar(containerColor = barSurfaceColor(state.appearance.barAlpha)) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .onGloballyPositioned { barTop = it.positionInRoot().y }
        ) {
            // 列数 = 当前模式页签数 + 1（末尾固定「设置」，四个模式共用同一个设置页）
            val itemWidth = maxWidth / (spec.tabs.size + 1)
            val indicatorX by animateDpAsState(
                targetValue = itemWidth * tabIndex,
                animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow),
                label = "modeNavIndicatorX"
            )
            // 指示器要贴在图标中心：图标中心的根坐标减去底栏顶部，再往上半个指示器高度（32dp / 2）
            val indicatorY = if (iconCenterY >= 0f) {
                with(density) { (iconCenterY - barTop - 16.dp.toPx()).toDp() }
            } else {
                0.dp
            }
            Box(
                modifier = Modifier
                    .offset(x = indicatorX, y = indicatorY)
                    .width(itemWidth)
                    .height(32.dp)
                    .padding(horizontal = 12.dp)
                    .clip(CircleShape)
                    .background(hint.copy(alpha = 0.18f))
            )
            Row(modifier = Modifier.fillMaxWidth()) {
                spec.tabs.forEachIndexed { index, tab ->
                    val selected = index == tabIndex
                    NavigationBarItem(
                        modifier = Modifier.weight(1f),
                        selected = selected,
                        onClick = { vm.setModeTab(spec.mode.id, tab.id) },
                        icon = {
                            val painter = painterResource(if (selected) tab.iconSelected else tab.icon)
                            // 指示器要贴图标中心：量 Icon 本身而不是整格（整格含文字标签，中心会偏下）
                            val iconModifier = Modifier
                                .size(24.dp)
                                .then(
                                    if (index == 0) {
                                        Modifier.onGloballyPositioned {
                                            iconCenterY = it.positionInRoot().y + it.size.height / 2f
                                        }
                                    } else {
                                        Modifier
                                    }
                                )
                            // 角标只挂在当前选中项：宿主的 onBadge 是整模式粒度，不细分到具体 tab
                            if (state.modeBadge > 0 && selected) {
                                BadgedBox(
                                    badge = { Badge { Text(state.modeBadge.coerceAtMost(99).toString()) } }
                                ) {
                                    Icon(
                                        painter = painter,
                                        contentDescription = stringResource(tab.label),
                                        modifier = iconModifier
                                    )
                                }
                            } else {
                                Icon(
                                    painter = painter,
                                    contentDescription = stringResource(tab.label),
                                    modifier = iconModifier
                                )
                            }
                        },
                        // 底栏标签同样垫一层小卡片：贴着栏底，自定义背景透出来时也读得清
                        label = {
                            Text(
                                text = stringResource(tab.label),
                                modifier = Modifier.textPlateBackground(
                                    horizontalPadding = 6.dp,
                                    verticalPadding = 1.dp
                                )
                            )
                        },
                        colors = NavigationBarItemDefaults.colors(
                            indicatorColor = Color.Transparent,
                            selectedIconColor = hint,
                            selectedTextColor = hint,
                            unselectedIconColor = LocalOnBar.current.copy(alpha = 0.6f),
                            unselectedTextColor = LocalOnBar.current.copy(alpha = 0.6f)
                        )
                    )
                }
                NavigationBarItem(
                    modifier = Modifier.weight(1f),
                    selected = false,
                    onClick = { vm.openSettings() },
                    icon = {
                        Icon(
                            painter = painterResource(R.drawable.ic_tab_settings),
                            contentDescription = stringResource(R.string.app_nav_settings),
                            modifier = Modifier.size(24.dp)
                        )
                    },
                    label = {
                        Text(
                            text = stringResource(R.string.app_nav_settings),
                            modifier = Modifier.textPlateBackground(
                                horizontalPadding = 6.dp,
                                verticalPadding = 1.dp
                            )
                        )
                    },
                    colors = NavigationBarItemDefaults.colors(
                        indicatorColor = Color.Transparent,
                        selectedIconColor = hint,
                        selectedTextColor = hint,
                        unselectedIconColor = LocalOnBar.current.copy(alpha = 0.6f),
                        unselectedTextColor = LocalOnBar.current.copy(alpha = 0.6f)
                    )
                )
            }
        }
    }
}

@Composable
private fun TabScaffold(
    state: UiState,
    vm: AppViewModel,
    modifier: Modifier = Modifier,
    showBottomBar: Boolean = true,
    showTopBar: Boolean = true
) {
    // 模式与底栏项都从 UiState 的字符串 id 解析出来：旋转 / 进程重建后仍在，不依赖组合内状态
    val spec = ModeSpecs.of(AppMode.fromId(state.modeId))
    val tabIndex = spec.tabs.indexOfFirst { it.id == state.tabIdByMode[spec.mode.id] }.coerceAtLeast(0)
    val tab = spec.tabs[tabIndex]
    // 每个「模式 + 页签」各自保存一份可序列化状态：切走时存快照、切回时恢复，
    // 列表滚动位置因此不丢，同时不像 Pager 那样保留离屏组合（内存友好）。
    val saveableStateHolder = rememberSaveableStateHolder()
    Scaffold(
        modifier = modifier,
        containerColor = Color.Transparent,
        topBar = { if (showTopBar) ModeTopBar(state, vm, spec) },
        bottomBar = {
            Column {
                TaskBar(
                    task = state.task,
                    onCancel = { vm.cancelTask() },
                    minimized = state.taskMinimized,
                    onMinimize = if (state.taskFloatEnabled) ({ vm.minimizeTask() }) else null
                )
                if (showBottomBar) {
                    ModeBottomBar(state, vm, spec, tabIndex)
                }
            }
        }
    ) { pad ->
        // 内容页自己会 padding(pad)（首页 / 本地 / 历史都是这个约定），这里不再套一层，避免双重留白。
        // 不用 Pager：四个模式同时组合会把堆内存顶起来。改用 SaveableStateProvider
        // 按「模式 + 页签」保存状态，效果等价于保留子页状态而不留离屏组合。
        val env = ModeEnv(
            state = state,
            vm = vm,
            spec = spec,
            tab = tab,
            tabIndex = tabIndex,
            innerPadding = pad,
            onBadge = vm::setModeBadge
        )
        Box(modifier = Modifier.fillMaxSize()) {
            saveableStateHolder.SaveableStateProvider(spec.mode.id + ":" + tab.id) {
                ModeHosts.Content(env)
            }
        }
    }
}

@Composable
private fun SideRail(state: UiState, vm: AppViewModel, landscape: Boolean = false, availableWidth: Dp = 360.dp) {
    val spec = ModeSpecs.of(AppMode.fromId(state.modeId))
    val tabIndex = spec.tabs.indexOfFirst { it.id == state.tabIdByMode[spec.mode.id] }.coerceAtLeast(0)
    val collapsed = state.railCollapsed
    val expandedWidth = (availableWidth * 0.30f).coerceIn(150.dp, 260.dp)
    val width by animateDpAsState(if (collapsed) 56.dp else expandedWidth, label = "railWidth")
    val density = LocalDensity.current
    val hint = LocalHintColor.current
    // 当前模式 3 项 + 「我的」
    val itemCount = spec.tabs.size + 1
    val itemBounds = remember(itemCount) {
        mutableStateListOf<Rect>().apply { repeat(itemCount) { add(Rect.Zero) } }
    }
    Surface(
        modifier = Modifier
            .width(width)
            .fillMaxHeight(),
        color = barSurfaceColor(state.appearance.barAlpha),
        contentColor = LocalOnBar.current
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            // 选中块先画在底层，图标文字叠在上面
            val sel = itemBounds[tabIndex]
            if (sel.height > 0f) {
                Box(
                    modifier = Modifier
                        .offset(
                            x = with(density) { (sel.left + 6.dp.toPx()).toDp() },
                            y = with(density) { (sel.top + 2.dp.toPx()).toDp() }
                        )
                        .width(with(density) { (sel.width - 12.dp.toPx()).toDp() })
                        .height(with(density) { (sel.height - 4.dp.toPx()).toDp() })
                        .clip(RoundedCornerShape(12.dp))
                        .background(hint)
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxHeight()
                    .padding(vertical = 6.dp),
                horizontalAlignment = if (collapsed) Alignment.CenterHorizontally else Alignment.Start
            ) {
                IconButton(onClick = { vm.toggleRail() }) {
                    Icon(
                        imageVector = if (collapsed) {
                            Icons.AutoMirrored.Filled.KeyboardArrowRight
                        } else {
                            Icons.AutoMirrored.Filled.KeyboardArrowLeft
                        },
                        contentDescription = stringResource(
                            if (collapsed) R.string.app_rail_expand else R.string.app_rail_collapse
                        )
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                spec.tabs.forEachIndexed { index, tab ->
                    val selected = index == tabIndex
                    RailItem(
                        selected = selected,
                        collapsed = collapsed,
                        label = stringResource(tab.label),
                        onClick = { vm.setModeTab(spec.mode.id, tab.id) },
                        onBounds = { itemBounds[index] = it }
                    ) {
                        Icon(
                            painter = painterResource(if (selected) tab.iconSelected else tab.icon),
                            contentDescription = stringResource(tab.label),
                            tint = if (selected) onAccentColor(hint) else LocalOnBar.current.copy(alpha = 0.6f),
                            modifier = Modifier.size(if (collapsed) 22.dp else 24.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(2.dp))
                // 「设置」固定在页签下面：与底栏末尾同一入口，四个模式进入同一个设置页
                RailItem(
                    selected = false,
                    collapsed = collapsed,
                    label = stringResource(R.string.app_nav_settings),
                    onClick = { vm.openSettings() },
                    onBounds = { }
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_tab_settings),
                        contentDescription = stringResource(R.string.app_nav_settings),
                        tint = LocalOnBar.current.copy(alpha = 0.6f),
                        modifier = Modifier.size(if (collapsed) 22.dp else 24.dp)
                    )
                }
            }
        }
    }
}

/** 侧边栏单项：图标 +（展开时）文字，选中底色由 [SideRail] 在底层画 */
@Composable
private fun RailItem(
    selected: Boolean,
    collapsed: Boolean,
    label: String,
    onClick: () -> Unit,
    onBounds: (Rect) -> Unit,
    content: @Composable () -> Unit
) {
    val fg = if (selected) onAccentColor(LocalHintColor.current) else LocalOnBar.current.copy(alpha = 0.6f)
    Row(
        modifier = Modifier
            .padding(horizontal = 6.dp, vertical = 2.dp)
            .onGloballyPositioned {
                val pos = it.positionInParent()
                onBounds(Rect(pos.x, pos.y, pos.x + it.size.width, pos.y + it.size.height))
            }
            .clip(RoundedCornerShape(12.dp))
            .semantics { this.selected = selected }
            .clickable(onClick = onClick)
            .then(if (collapsed) Modifier.width(44.dp) else Modifier.fillMaxWidth())
            .padding(horizontal = if (collapsed) 0.dp else 10.dp, vertical = if (collapsed) 8.dp else 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (collapsed) Arrangement.Center else Arrangement.Start
    ) {
        content()
        if (!collapsed) {
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = label,
                color = fg,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.textPlateBackground(horizontalPadding = 6.dp, verticalPadding = 1.dp)
            )
        }
    }
}
