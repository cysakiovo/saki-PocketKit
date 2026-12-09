package com.saki.videocut.splash

import android.content.Context
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.saki.videocut.R
import java.util.Calendar
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.random.Random

/**
 * H4：静态开屏闸门（v1.8.0）。
 *
 * 行为：
 * - [showSplash] 为 true 时先画一帧静态开屏（底色 + 居中图标 + 一行短句），停留
 *   [SplashTiming.DURATION_MS] 后回调 [onFinish]；首帧不含任何时间轴动画。
 * - 系统「移除动画」（Settings.Global.ANIMATOR_DURATION_SCALE == 0）时不停留，直接 [onFinish]。
 * - 内容 [content] 从第一次组合起就参与组合，只是被开屏盖住；开屏一撤立刻可见，
 *   所以开屏不会额外拖慢冷启动后的首页出现时间。
 *
 * 约束（H4 任务书）：只做静态首帧，四图标弹出 / 汇聚 / 笔写标题 / 小字淡入全部留到 v1.9.0；
 * 本文件禁止出现 Lottie、Animatable、animate*AsState 之类的东西。
 *
 * @param onFirstFrame 开屏页首帧真正落到屏幕上时回调一次。MainActivity 用它决定何时放系统开屏走，
 *                     这样「系统开屏 → 自有开屏」之间不会露出第三方底色。
 */
@Composable
fun SplashGate(
    showSplash: Boolean,
    onFinish: () -> Unit,
    onFirstFrame: () -> Unit = {},
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    // 首帧就已经是开屏，不需要等 effect 跑起来再显示，避免中间露出 content 一帧
    var visible by remember { mutableStateOf(showSplash) }
    val frameReported = remember { AtomicBoolean(false) }
    val notifyFirstFrame: () -> Unit = remember(onFirstFrame) {
        { if (frameReported.compareAndSet(false, true)) onFirstFrame() }
    }

    if (showSplash) {
        LaunchedEffect(Unit) {
            // 兜底上报：draw 回调在个别机型/极端卡顿下可能赶不上系统开屏的放行判断，
            // 这里最多再等 FIRST_FRAME_FALLBACK_MS 就强制上报一次（draw 正常时不会重复上报）。
            launch {
                delay(SplashTiming.FIRST_FRAME_FALLBACK_MS)
                notifyFirstFrame()
            }
            if (SplashTiming.animationsDisabled(context)) {
                visible = false
                onFinish()
                return@LaunchedEffect
            }
            delay(SplashTiming.DURATION_MS)
            visible = false
            onFinish()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        content()
        if (visible) {
            SplashPage(modifier = Modifier.fillMaxSize().reportFirstDraw(notifyFirstFrame))
        }
    }
}

/** 开屏页：底色 + 居中图标 + 一行短句，全部静态。 */
@Composable
private fun SplashPage(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val line = remember { SplashLine.resolve(context) }
    Box(
        modifier = modifier.background(colorResource(R.color.splash_background)),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Image(
                painter = painterResource(R.drawable.ic_splash_icon),
                contentDescription = stringResource(R.string.splash_logo_content_description),
                modifier = Modifier.size(104.dp)
            )
            Spacer(modifier = Modifier.height(20.dp))
            Text(
                text = line,
                style = MaterialTheme.typography.bodyMedium,
                // 底色是固定资源（必须与系统开屏一致），文字色也用同一套资源，深浅色都有对比度
                color = colorResource(R.color.splash_foreground),
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 32.dp)
            )
        }
    }
}

/** 内容画完之后回调一次；用来告诉 Activity「开屏首帧已经上屏」。 */
private fun Modifier.reportFirstDraw(onDrawn: () -> Unit): Modifier = drawWithContent {
    drawContent()
    onDrawn()
}

/** H4：开屏停留时长与「移除动画」判定。 */
internal object SplashTiming {

    /**
     * 停留时长。计划要求 600~900ms，取 720ms；
     * 加上系统开屏与首帧组合的时间，冷启动仍在 2.4s 验收线内。
     */
    const val DURATION_MS = 720L

    /** 首帧上报的兜底等待；超过这个时间就认定开屏已经上屏，强制放行系统开屏。 */
    const val FIRST_FRAME_FALLBACK_MS = 260L

    /**
     * 系统是否关掉了动画（缩放动画 = 0）。
     * 读失败一律按「没关」处理：宁可多显示 720ms，也不要把开屏卡住。
     */
    fun animationsDisabled(context: Context): Boolean = runCatching {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        ) == 0f
    }.getOrDefault(false)
}

/**
 * H4：开屏短句的取句逻辑（时段库 / 通用库 / 上次句子都经 [SplashLinePicker]）。
 * 只负责把资源数组喂给它、记住上次显示的那句，不自己实现任何选句规则。
 */
internal object SplashLine {

    private const val PREFS_NAME = "splash"
    private const val KEY_LAST_LINE = "last_line"

    fun resolve(context: Context): String {
        val general = context.resources
            .getStringArray(R.array.splash_lines_general)
            .filter { it.isNotBlank() }
        val byPeriod: Map<DayPeriod, List<String>> = mapOf(
            DayPeriod.EARLY_MORNING to R.array.splash_lines_early_morning,
            DayPeriod.MORNING to R.array.splash_lines_morning,
            DayPeriod.NOON to R.array.splash_lines_noon,
            DayPeriod.AFTERNOON to R.array.splash_lines_afternoon,
            DayPeriod.EVENING to R.array.splash_lines_evening,
            DayPeriod.LATE_NIGHT to R.array.splash_lines_late_night
        ).mapValues { (_, resId) ->
            context.resources.getStringArray(resId).filter { it.isNotBlank() }
        }

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastLine = prefs.getString(KEY_LAST_LINE, null)
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val picked = SplashLinePicker.pick(
            hour = hour,
            general = general,
            byPeriod = byPeriod,
            lastLine = lastLine,
            rnd = Random(System.nanoTime())
        )
        if (picked.isBlank()) {
            // 数组缺失或为空时的兜底，任何时候都不该走到这里
            return context.getString(R.string.splash_line_default)
        }
        runCatching { prefs.edit().putString(KEY_LAST_LINE, picked).apply() }
        return picked
    }
}
