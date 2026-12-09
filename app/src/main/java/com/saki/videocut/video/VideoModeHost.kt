package com.saki.videocut.video

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import com.saki.videocut.mode.ModeEnv
import com.saki.videocut.ui.FilesScreen
import com.saki.videocut.ui.HistoryScreen
import com.saki.videocut.ui.HomeScreen

/**
 * 视频模式内容宿主（任务 H1）。
 *
 * v1.8.0 之前这三页直接分发在 ui/AppShell.kt 的 TabScaffold 里，这里只是整段搬家：
 * 页面内部实现、参数、padding 处理都没有改动，切换动画沿用原来的淡入淡出。
 * 页面自己会按 pad 加内边距，所以外层不要再套 padding，否则会双重留白。
 */
@Composable
fun VideoModeHost(env: ModeEnv) {
    // 用 tab id 作为动画目标，切换模式后回到该模式上次的 tab 时也能触发同一次淡入淡出
    AnimatedContent(
        targetState = env.tab.id,
        transitionSpec = { fadeIn(tween(220)) togetherWith fadeOut(tween(150)) },
        label = "videoTab",
    ) { tabId ->
        when (tabId) {
            "local" -> FilesScreen(env.state, env.vm, env.innerPadding)
            "history" -> HistoryScreen(env.state, env.vm, env.innerPadding)
            // "home" 与任何未知 id 都回落到首页，保证状态异常时不出现空白页
            else -> HomeScreen(env.state, env.vm, env.innerPadding)
        }
    }
}
