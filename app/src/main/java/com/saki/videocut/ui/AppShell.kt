package com.saki.videocut.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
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
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Person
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import com.saki.videocut.Tab
import com.saki.videocut.TaskKind
import com.saki.videocut.UiState
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.res.stringResource
import com.saki.videocut.R

private data class NavItem(
    val tab: Tab,
    val selectedIcon: ImageVector,
    val icon: ImageVector,
    val titleRes: Int
)

private val navItems = listOf(
    NavItem(Tab.HOME, Icons.Filled.Home, Icons.Outlined.Home, R.string.app_nav_title_home),
    NavItem(Tab.FILES, Icons.Filled.Folder, Icons.Outlined.Folder, R.string.app_nav_title_files),
    NavItem(Tab.TOOLS, Icons.Filled.Build, Icons.Outlined.Build, R.string.app_nav_title_tools),
    NavItem(Tab.HISTORY, Icons.Filled.History, Icons.Outlined.History, R.string.app_nav_title_history),
    NavItem(Tab.ME, Icons.Filled.Person, Icons.Outlined.Person, R.string.app_nav_title_me)
)

/**
 * 应用骨架：背景层之上放导航（底部栏 / 可收起侧边栏）+ 页面容器。
 * 播放页与编辑页是全屏页，返回时回到当前 Tab。
 */
@Composable
fun AppShell(state: UiState, vm: AppViewModel) {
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
    LaunchedEffect(Unit) {
        delay(600)
        PersonalizePrewarm.warmOnce(appContext, vm.state.value.appearance)
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        // 横屏手机：宽明显大于高且高度吃紧，用宽高比判断而不是写死尺寸
        val landscape = maxWidth > maxHeight * 1.15f && maxHeight < 480.dp
        // 宽屏或横屏都走侧边栏；横屏时自动收起并隐藏顶栏，把空间留给内容
        val useRail = maxWidth >= 600.dp || landscape || state.appearance.navStyle == 1
        LaunchedEffect(landscape) {
            if (landscape && useRail && !state.railCollapsed) vm.toggleRail()
        }
        val shellWidth = maxWidth
        when (val s = state.screen) {
            // 首页 / 个性化 / 设置共用一次共享轴过渡：设置页原来硬切，新页首帧直接顶掉旧页，观感生硬
            is Screen.Home, is Screen.Personalize, is Screen.Settings -> AnimatedContent(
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
                            is Screen.Personalize, is Screen.Settings -> 1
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
                        TabScaffold(
                            state = state,
                            vm = vm,
                            modifier = Modifier.weight(1f),
                            showBottomBar = !useRail,
                            showTopBar = !landscape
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
            state.screen is Screen.Settings
        if (state.securityOpen && onTabPage) SecurityDialog(onDismiss = { vm.dismissSecurity() })
        if (state.noticeOpen && !state.securityOpen && onTabPage) {
            NoticeDialog(
                onDismiss = { vm.dismissNotice(false) },
                onConfirm = { dontShowToday -> vm.dismissNotice(dontShowToday) }
            )
        }
        if (state.update.dialogOpen && (onTabPage || state.update.error != null)) UpdateDialog(state, vm)
        state.error?.let { info ->
            ErrorDialog(
                info = info,
                onDismiss = { vm.dismissError() },
                onCopyGroup = { vm.copyFeedbackGroup() }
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

@Composable
private fun TabScaffold(
    state: UiState,
    vm: AppViewModel,
    modifier: Modifier,
    showBottomBar: Boolean,
    showTopBar: Boolean = true
) {
    val current = navItems.first { it.tab == state.tab }
    val density = LocalDensity.current
    // 底部栏与图标中心的实测位置（窗口坐标），用来把滑动指示器对齐到图标中心
    var barTop by remember { mutableStateOf(Float.NaN) }
    var iconCenterY by remember { mutableStateOf(Float.NaN) }
    Scaffold(
        modifier = modifier,
        containerColor = Color.Transparent,
        topBar = {
            if (showTopBar) {
                Column {
                    TopAppBar(
                        title = { Text(stringResource(current.titleRes), fontWeight = FontWeight.SemiBold) },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = barSurfaceColor(state.appearance.barAlpha),
                            titleContentColor = LocalOnBar.current,
                            navigationIconContentColor = LocalOnBar.current,
                            actionIconContentColor = LocalOnBar.current
                        )
                    )
                }
            }
        },
        bottomBar = {
            Column {
                TaskBar(
                    task = state.task,
                    onCancel = { vm.cancelTask() },
                    minimized = state.taskMinimized,
                    onMinimize = if (state.taskFloatEnabled) ({ vm.minimizeTask() }) else null
                )
                if (showBottomBar) {
                    NavigationBar(
                        containerColor = barSurfaceColor(state.appearance.barAlpha)
                    ) {
                        BoxWithConstraints(
                            modifier = Modifier
                                .fillMaxWidth()
                                .onGloballyPositioned { coords ->
                                    val top = coords.positionInRoot().y
                                    if (top != barTop) barTop = top
                                }
                        ) {
                            val itemWidth = maxWidth / navItems.size
                            val selectedIndex = navItems
                                .indexOfFirst { it.tab == state.tab }
                                .coerceAtLeast(0)
                            val indicatorX by animateDpAsState(
                                targetValue = itemWidth * selectedIndex,
                                animationSpec = spring(
                                    dampingRatio = Spring.DampingRatioNoBouncy,
                                    stiffness = Spring.StiffnessMediumLow
                                ),
                                label = "navIndicator"
                            )
                            val indicatorY = if (barTop.isNaN() || iconCenterY.isNaN()) {
                                12.dp
                            } else {
                                (with(density) { (iconCenterY - barTop).toDp() } - 16.dp)
                                    .coerceAtLeast(0.dp)
                            }
                            // 选中指示器：先画在各项下面，横向位置用弹簧动画滑过去
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopStart)
                                    .offset(x = indicatorX, y = indicatorY)
                                    .width(itemWidth)
                                    .height(32.dp)
                                    .padding(horizontal = 12.dp)
                                    .clip(CircleShape)
                                    .background(LocalHintColor.current.copy(alpha = 0.18f))
                            )
                            Row(modifier = Modifier.fillMaxWidth()) {
                                navItems.forEachIndexed { index, n ->
                                    val selected = state.tab == n.tab
                                    NavigationBarItem(
                                        modifier = Modifier.weight(1f),
                                        selected = selected,
                                        onClick = { vm.setTab(n.tab) },
                                        icon = {
                                            Icon(
                                                imageVector = if (selected) n.selectedIcon else n.icon,
                                                contentDescription = stringResource(n.tab.labelRes),
                                                modifier = Modifier.onGloballyPositioned { coords ->
                                                    if (index == 0) {
                                                        val center = coords.positionInRoot().y +
                                                            coords.size.height / 2f
                                                        if (center != iconCenterY) iconCenterY = center
                                                    }
                                                }
                                            )
                                        },
                                        label = { Text(stringResource(n.tab.labelRes)) },
                                        colors = NavigationBarItemDefaults.colors(
                                            indicatorColor = Color.Transparent,
                                            selectedIconColor = LocalHintColor.current,
                                            selectedTextColor = LocalHintColor.current,
                                            unselectedIconColor = LocalOnBar.current.copy(alpha = 0.6f),
                                            unselectedTextColor = LocalOnBar.current.copy(alpha = 0.6f)
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
    ) { pad ->
        AnimatedContent(
            targetState = state.tab,
            transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(150)) },
            label = "tab"
        ) { tab ->
            when (tab) {
                Tab.HOME -> HomeScreen(state, vm, pad)
                Tab.FILES -> FilesScreen(state, vm, pad)
                Tab.TOOLS -> ToolsScreen(state, vm, pad)
                Tab.HISTORY -> HistoryScreen(state, vm, pad)
                Tab.ME -> ProfileScreen(state, vm, pad)
            }
        }
    }
}

/** 侧边导航栏：点顶部箭头收起成图标条 / 展开成图标+文字 */
@Composable
private fun SideRail(
    state: UiState,
    vm: AppViewModel,
    landscape: Boolean = false,
    availableWidth: Dp = 360.dp
) {
    val collapsed = state.railCollapsed
    // 展开宽度按可用宽度取比例，不写死；收起态只留图标宽度
    val expandedWidth = (availableWidth * 0.30f).coerceIn(150.dp, 260.dp)
    val width by animateDpAsState(
        targetValue = if (collapsed) 56.dp else expandedWidth,
        label = "railWidth"
    )
    val density = LocalDensity.current
    val hint = LocalHintColor.current
    val selectedIndex = navItems.indexOfFirst { it.tab == state.tab }.coerceAtLeast(0)
    // 各项在侧栏内容区内的实测矩形，用来让选中块滑过去
    val itemBounds = remember {
        mutableStateListOf<Rect>().apply { repeat(navItems.size) { add(Rect.Zero) } }
    }
    Surface(
        modifier = Modifier
            .width(width)
            .fillMaxHeight(),
        color = barSurfaceColor(state.appearance.barAlpha),
        contentColor = LocalOnBar.current
    ) {
        // 选中块：先画在各项下面，竖直位置用弹簧动画滑过去
        val target = itemBounds[selectedIndex]
        if (target != Rect.Zero) {
            val indicatorTop by animateDpAsState(
                targetValue = with(density) { target.top.toDp() },
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow
                ),
                label = "railIndicator"
            )
            // 实测矩形含各项外侧的 6.dp/2.dp 内边距，选中块按同样的内缩还原原来的圆角底
            Box(
                modifier = Modifier
                    .offset(
                        x = with(density) { target.left.toDp() } + 6.dp,
                        y = indicatorTop + 2.dp
                    )
                    .width(with(density) { target.width.toDp() } - 12.dp)
                    .height(with(density) { target.height.toDp() } - 4.dp)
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
                    contentDescription = if (collapsed) stringResource(R.string.app_rail_expand) else stringResource(R.string.app_rail_collapse)
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            navItems.forEachIndexed { index, n ->
                val selected = state.tab == n.tab
                // 选中项用提示色做底（由上方滑动的选中块负责），文字与图标取提示色上的可读色；未选中项用条上文字色降透明度
                val fg = if (selected) {
                    onAccentColor(hint)
                } else {
                    LocalOnBar.current.copy(alpha = 0.6f)
                }
                Row(
                    modifier = Modifier
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                        .onGloballyPositioned { coords ->
                            val p = coords.positionInParent()
                            val rect = Rect(
                                p.x,
                                p.y,
                                p.x + coords.size.width,
                                p.y + coords.size.height
                            )
                            if (itemBounds[index] != rect) itemBounds[index] = rect
                        }
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { vm.setTab(n.tab) }
                        .then(if (collapsed) Modifier.width(44.dp) else Modifier.fillMaxWidth())
                        .padding(
                            horizontal = if (collapsed) 0.dp else 10.dp,
                            vertical = if (collapsed) 8.dp else 9.dp
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = if (collapsed) Arrangement.Center else Arrangement.Start
                ) {
                    Icon(
                        imageVector = if (selected) n.selectedIcon else n.icon,
                        contentDescription = stringResource(n.tab.labelRes),
                        tint = fg,
                        modifier = Modifier.size(if (collapsed) 22.dp else 24.dp)
                    )
                    if (!collapsed) {
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(text = stringResource(n.tab.labelRes), color = fg, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}
