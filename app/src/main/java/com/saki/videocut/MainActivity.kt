package com.saki.videocut

import android.view.animation.DecelerateInterpolator
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen // H4
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.saki.videocut.data.SettingsStore // H4
import com.saki.videocut.splash.SplashGate // H4
import com.saki.videocut.splash.SplashTimeline
import com.saki.videocut.splash.SplashTiming // H4
import com.saki.videocut.ui.AppShell
import com.saki.videocut.util.LocaleManager
import com.saki.videocut.ui.BackgroundLayer
import com.saki.videocut.ui.SakiVideoCutTheme
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.union

class MainActivity : ComponentActivity() {

    /** 按设置页里选的语言包装 Context，让 stringResource 取到对应语言。 */
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleManager.wrap(newBase))
    }


    private val vm: AppViewModel by viewModels()

    // API 24–28 写公共目录需要 WRITE_EXTERNAL_STORAGE；沿用 ActivityResultContracts 主动请求，
    // 未授权时 MediaStoreSaver 返回 null，不假设权限天然存在。API 29+ 走分区存储，无需该权限。
    private val legacyStoragePermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ -> }

    /** 由外观设置里的「沉浸式全屏」开关驱动 */
    private var immersive = true

    // H4：本次启动是否出开屏页。只有「冷启动 + 设置里显示开屏为开 + 系统没关动画」才出；
    // 从后台返回、系统重建 Activity、外部分享进来的 Intent 都不出开屏。
    private var showSplash = false

    // H4：自有开屏页的首帧是否已经画到屏幕上。仅用于诊断，不再参与系统开屏的放行判断。
    // 原因见下面 splashKeepStartUptime 的注释：拿它当放行条件会死锁。
    @Volatile
    private var splashFirstFrameDrawn = false

    // H4：留住系统开屏的起算时间。
    // 系统开屏的放行条件必须只看时间：core-splashscreen / 框架是靠 window 的 OnPreDrawListener
    // 拦住第一帧来「压住」开屏的，一旦把放行条件写成「等自有开屏首帧回调」，就变成了
    // 回调等绘制、绘制等回调的死锁——v1.8.0 首个 debug 包就是这么卡死在开屏页的。
    private val splashKeepStartUptime = SystemClock.uptimeMillis()

    override fun onCreate(savedInstanceState: Bundle?) {
        // H4：installSplashScreen() 必须在 super.onCreate() 之前调用。
        // 这里只决定要不要留住系统开屏，不做任何开屏动画。
        val splashScreen = installSplashScreen()
        showSplash = shouldShowSplash(savedInstanceState)
        // 只看时间：到点一定放行，任何机型都不可能卡死；期间露出的底色与自有开屏、
        // windowBackground 都是同一个 @color/splash_background，不会闪别的颜色。
        splashScreen.setKeepOnScreenCondition {
            showSplash && SystemClock.uptimeMillis() - splashKeepStartUptime < SPLASH_KEEP_MS
        }

        // H4：系统开屏图标退出时淡出，而不是默认的放大+淡出，避免和自己动画的第一拍打架。
        // 这里刻意用 ViewPropertyAnimator（不是 Compose）：它在 View 层跑，并且必须保证
        // 一定调用 provider.remove()，否则开屏视图会永久盖住界面。
        splashScreen.setOnExitAnimationListener { provider ->
            val view = provider.view
            var removed = false
            val removeOnce = {
                if (!removed) {
                    removed = true
                    provider.remove()
                }
            }
            if (SplashTiming.animationsDisabled(this@MainActivity)) {
                removeOnce()
            } else {
                view.animate()
                    .alpha(0f)
                    .setDuration(SYSTEM_EXIT_FADE_MS)
                    .setInterpolator(DecelerateInterpolator())
                    .withEndAction { removeOnce() }
                    .start()
                // 兜底：动画被系统掐掉时也要把视图撤掉
                view.postDelayed({ removeOnce() }, SYSTEM_EXIT_FADE_MS + 160L)
            }
        }
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            legacyStoragePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        }
        if (intent?.action == Intent.ACTION_SEND) {
            intent.getStringExtra(Intent.EXTRA_TEXT)?.let { text ->
                if (text.isNotBlank()) {
                    vm.setInput(text)
                    vm.parse()
                }
            }
        }
        setContent {
            val state by vm.state.collectAsState()
            SideEffect {
                immersive = state.appearance.immersive
                applyImmersive()
            }
            val immersive = state.appearance.immersive
            // 播放页/剪辑页/增强页在沉浸式下整屏铺满；首页与个性化页只避开刘海两侧，顶部不留空隙
            val fullBleed = immersive &&
                (state.screen is Screen.Player || state.screen is Screen.Editor || state.screen is Screen.Enhance)
            // 冷启动开屏动画结束前，不创建启动类弹窗（安全声明 / 公告 / 更新）；
            // 跳过开屏（未显示 / 动画关闭 / 分享进入 / Activity 重建）时直接允许弹窗。
            var splashDone by remember { mutableStateOf(!showSplash) }
            SakiVideoCutTheme(state.appearance, state.bgPalette) {
                // H4：开屏闸门。内容照常组合，静态开屏页盖在上面；下面 Box 的缩进刻意不改，
                // 让这次 diff 只有开屏相关的新增行。
                SplashGate(
                    showSplash = showSplash,
                    onFinish = { splashDone = true },
                    onFirstFrame = { splashFirstFrameDrawn = true }
                ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    BackgroundLayer(state.appearance)
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .then(
                                when {
                                    fullBleed -> Modifier
                                    immersive -> Modifier.windowInsetsPadding(
                                        WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)
                                    )
                                    else -> Modifier.windowInsetsPadding(
                                        WindowInsets.systemBars.union(WindowInsets.displayCutout)
                                    )
                                }
                            )
                            .imePadding()
                    ) {
                        AppShell(state, vm, allowStartupDialogs = splashDone)
                    }
                }
                }
            }
        }
    }

    // H4：开屏只在「真正的冷启动」出现。以下情况直接跳过开屏：
    //  1) savedInstanceState != null —— 系统重建 / 配置变化；
    //  2) 外部分享或打开链接进来 —— 用户想马上看到内容；
    //  3) 设置里关了「显示开屏」，或系统关掉了动画（ANIMATOR_DURATION_SCALE == 0）。
    private fun shouldShowSplash(savedInstanceState: Bundle?): Boolean {
        if (savedInstanceState != null) return false
        val action = intent?.action
        if (action == Intent.ACTION_SEND || action == Intent.ACTION_VIEW) return false
        if (!SettingsStore.readShowSplash(this)) return false
        return !SplashTiming.animationsDisabled(this)
    }

    override fun onResume() {
        super.onResume()
        applyImmersive()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersive()
    }

    private companion object {
        /**
         * 系统开屏压住的时间，就是自有开屏时间轴的交接点。
         * 只做「系统开屏 → 自有开屏」的衔接，不做首帧等待：
         * 必须远小于 SplashTimeline.TOTAL_MS（2800ms），四件工具与字标才有机会被看到；
         * 同时也要留出余量给系统开屏的退出动画（SYSTEM_EXIT_FADE_MS）。
         */
        const val SPLASH_KEEP_MS = SplashTimeline.SYSTEM_HANDOFF_MS

        /** 系统开屏图标的退出淡出时长。 */
        const val SYSTEM_EXIT_FADE_MS = 100L
    }

    private fun applyImmersive() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        if (immersive) {
            controller.hide(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }
}
