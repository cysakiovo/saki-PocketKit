package com.saki.videocut.ui

import android.content.Context
import android.util.Log
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import com.saki.videocut.Appearance
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 个性化页首帧要用的滚动状态集合。
 *
 * 这些状态原本在 PersonalizeScreen 内部 remember，点「个性化」那一帧才创建；
 * 现在提到 AppShell 层（首页组合时）就建好，进入页面时直接复用，
 * 顺带让个性化页的滚动位置在离开再回来之后还能保留。
 */
@Stable
class PersonalizeWarmState(
    val listState: LazyListState,
    val accentScroll: ScrollState,
    val previewScroll: ScrollState,
    val gradientScroll: ScrollState,
    val solidScroll: ScrollState
)

/** 在 AppShell 层调用：提前建好个性化页要用的状态。 */
@Composable
fun rememberPersonalizeWarmState(): PersonalizeWarmState {
    val listState = rememberLazyListState()
    val accentScroll = rememberScrollState()
    val previewScroll = rememberScrollState()
    val gradientScroll = rememberScrollState()
    val solidScroll = rememberScrollState()
    return remember(listState, accentScroll, previewScroll, gradientScroll, solidScroll) {
        PersonalizeWarmState(listState, accentScroll, previewScroll, gradientScroll, solidScroll)
    }
}

/**
 * 个性化页预热：首页稳定后（AppShell 里 delay 600ms）在后台跑一次，把进入个性化页时的首帧重活提前做完。
 *
 * 1. 自定义背景图的大图解码链路：ImageCache.loadLocal(context, imageUri, maxWidth = 1440)
 *    （bgMode != 2 或 imageUri 为空时跳过）；
 * 2. 个性化页首次才会用到的控件类（Slider / Switch / FilterChip / Card / TopAppBar / LazyColumn 等）
 *    提前加载 + 校验，把类加载开销从首帧挪走；
 * 3. 主题色 / 渐变预设顶层 val 的类初始化（AccentPresets / GradientPresets / accentColorOf）；
 * 4. 返回箭头 ImageVector 的构建（纯数据，可以后台构建并写进图标自带的缓存）。
 *
 * 字符串都是硬编码字面量，没有资源加载可预热；中文字形缓存只能在主线程首帧产生，这里做不了。
 */
object PersonalizePrewarm {
    private const val TAG = "Prewarm"

    @Volatile
    private var started = false

    /** 进程内只跑一次（Activity 重建也不会重复预热）。返回是否真的执行了预热。 */
    suspend fun warmOnce(context: Context, appearance: Appearance): Boolean {
        if (started) return false
        started = true
        warm(context, appearance)
        return true
    }

    suspend fun warm(context: Context, appearance: Appearance) {
        runCatching {
            val t0 = System.nanoTime()
            val warmed = withContext(Dispatchers.Default) { warmStatics() }
            val decoded = warmBackground(context, appearance)
            val costMs = (System.nanoTime() - t0) / 1_000_000
            Log.d(TAG, "warm done: entries=$warmed decoded=$decoded cost=${costMs}ms")
        }.onFailure { Log.w(TAG, "warm failed", it) }
    }

    /** 背景图解码链路预热；bitmap 用完即弃，不额外常驻一份内存。 */
    private suspend fun warmBackground(context: Context, appearance: Appearance): Boolean {
        if (appearance.bgMode != 2 || appearance.imageUri.isBlank()) return false
        // loadLocal 内部已经切到 Dispatchers.IO，这里预热的是「读文件 + 采样解码」这条链路（页缓存、解码器类）
        val bmp = runCatching {
            ImageCache.loadLocal(context, appearance.imageUri, maxWidth = 1440)
        }.getOrNull()
        return bmp != null
    }

    /** 图标 / 预设列表 / 控件类的预热，全部吞掉异常，绝不影响主流程。 */
    private fun warmStatics(): Int {
        var ok = 0
        runCatching {
            AccentPresets.size
            GradientPresets.size
            SolidPresets.size
            onAccentColor(accentColorOf(Appearance()))
        }.onSuccess { ok++ }
        runCatching { Icons.AutoMirrored.Filled.ArrowBack }.onSuccess { ok++ }
        for (name in WARM_CLASSES) {
            if (runCatching { Class.forName(name) }.isSuccess) ok++
        }
        return ok
    }

    private val WARM_CLASSES = listOf(
        "androidx.compose.material3.SliderKt",
        "androidx.compose.material3.SwitchKt",
        "androidx.compose.material3.FilterChipKt",
        "androidx.compose.material3.CardKt",
        "androidx.compose.material3.AppBarKt",
        "androidx.compose.material3.ButtonKt",
        "androidx.compose.material3.ScaffoldKt",
        "androidx.compose.foundation.lazy.LazyListKt",
        "androidx.compose.foundation.lazy.LazyListState",
        "androidx.compose.foundation.ScrollState"
    )
}
