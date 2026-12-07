package com.saki.videocut

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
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
import androidx.compose.ui.Modifier
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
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

    override fun onCreate(savedInstanceState: Bundle?) {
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
            SakiVideoCutTheme(state.appearance, state.bgPalette) {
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
                        AppShell(state, vm)
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        applyImmersive()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersive()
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
