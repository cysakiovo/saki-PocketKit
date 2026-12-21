package com.saki.videocut.splash

import android.content.Context
import android.graphics.BitmapFactory
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.em
import com.saki.videocut.R
import java.util.Calendar
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.random.Random

/**
 * H4：开屏闸门（v1.8.0 静态版 / v1.9.0 完整动画版）。
 *
 * 行为：
 * - [showSplash] 为 true 时先画开屏页，按 [SplashTimeline] 的时间轴播完整动画，
 *   到 [SplashTimeline.FINISH_AT_MS] 回调 [onFinish]。
 * - 系统「移除动画」（Settings.Global.ANIMATOR_DURATION_SCALE == 0）时不停留，直接 [onFinish]。
 * - 内容 [content] 从第一次组合起就参与组合，只是被开屏盖住；开屏一撤立刻可见，
 *   所以开屏不会额外拖慢冷启动后的首页出现时间。
 *
 * 时钟只有一个：本函数内的 [withFrameNanos] 循环。所有相位都由 [SplashTimeline] 的
 * 纯函数按时钟算出来，页面上没有任何 animate*AsState / Animatable，因此：
 * 1. 任意一帧的画面都只取决于 elapsedMs，不需要状态机；
 * 2. 时间轴逻辑可以在 JVM 单测里跑（见 SplashTimelineTest）；
 * 3. 不会出现两条动画链互相等待（C-splash-hang.md 的教训）。
 *
 * 注意：系统开屏的放行条件在 MainActivity，只看时间（300ms），**绝不能**改回等首帧。
 *
 * @param onFirstFrame 开屏页首帧真正落到屏幕上时回调一次，MainActivity 用它确认交接完成。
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
    var elapsedMs by remember { mutableStateOf(0L) }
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
            val startNanos = withFrameNanos { it }
            while (visible) {
                val nowNanos = withFrameNanos { it }
                val elapsed = (nowNanos - startNanos) / 1_000_000L
                elapsedMs = elapsed
                if (SplashTimeline.isDone(elapsed)) break
            }
            elapsedMs = SplashTimeline.TOTAL_MS
            visible = false
            onFinish()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        content()
        if (visible) {
            SplashStage(
                elapsedMs = elapsedMs,
                modifier = Modifier.fillMaxSize().reportFirstDraw(notifyFirstFrame)
            )
        }
    }
}

/** 时间轴每一步对应的画面。全部只读 [elapsedMs]，没有内部动画状态。 */
@Composable
private fun SplashStage(elapsedMs: Long, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val line = remember { SplashLine.resolve(context) }
    val pageAlpha = SplashTimeline.pageAlpha(elapsedMs)
    val wordmark = remember {
        listOf(
            BitmapFactory.decodeResource(context.resources, R.drawable.ic_splash_wordmark_0),
            BitmapFactory.decodeResource(context.resources, R.drawable.ic_splash_wordmark_1),
            BitmapFactory.decodeResource(context.resources, R.drawable.ic_splash_wordmark_2)
        ).map { it.asImageBitmap() }
    }
    val foreground = colorResource(R.color.splash_foreground)
    val underlineBrush = Brush.horizontalGradient(
        listOf(
            colorResource(R.color.brand_coral),
            colorResource(R.color.brand_yellow),
            colorResource(R.color.brand_mint)
        )
    )
    val tagline = stringResource(R.string.splash_tagline)
    val markRatio = wordmark[0].height.toFloat() / wordmark[0].width.toFloat()

    BoxWithConstraints(
        modifier = modifier
            .background(colorResource(R.color.splash_background))
            .graphicsLayer { alpha = pageAlpha }
    ) {
        val markWidth = min(maxWidth * 0.82f, 300.dp)
        val markHeight = markWidth * markRatio
        val underlineT = SplashTimeline.underlineT(elapsedMs)
        val taglineT = SplashTimeline.taglineT(elapsedMs)
        val greetingT = SplashTimeline.greetingT(elapsedMs)

        Column(
            modifier = Modifier.align(Alignment.Center).offset(y = (-28).dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // 新字标三段（saki- / Pocket / Kit）：三张同画布 PNG 叠画，各自按时间轴上浮淡入
            Canvas(modifier = Modifier.size(markWidth, markHeight)) {
                val dst = IntSize(size.width.roundToInt(), size.height.roundToInt())
                for (index in 0 until SplashTimeline.WORDMARK_COUNT) {
                    val t = SplashTimeline.wordmarkT(elapsedMs, index)
                    if (t <= 0f) continue
                    val rise = SplashTimeline.wordmarkRiseDp(elapsedMs, index).dp.toPx()
                    translate(top = rise) {
                        drawImage(image = wordmark[index], dstSize = dst, alpha = t)
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            // 三色下划线：从中心向两侧展开；宽度固定由 graphicsLayer.scaleX 驱动
            Box(
                modifier = Modifier
                    .width(120.dp)
                    .height(3.dp)
                    .graphicsLayer {
                        scaleX = underlineT
                        alpha = if (underlineT > 0f) 1f else 0f
                    }
                    .clip(RoundedCornerShape(50))
                    .background(underlineBrush)
            )
            Spacer(Modifier.height(12.dp))
            // 新副标（四语言）：小号、略放宽字距，沿用旧主句的暖灰但更轻
            Text(
                text = tagline,
                style = MaterialTheme.typography.labelSmall,
                color = foreground.copy(alpha = 0.65f),
                textAlign = TextAlign.Center,
                letterSpacing = 0.04.em,
                modifier = Modifier
                    .padding(horizontal = 8.dp)
                    .graphicsLayer {
                        alpha = taglineT
                        translationY = SplashTimeline.taglineRiseDp(elapsedMs).dp.toPx()
                    }
            )
            Spacer(Modifier.height(8.dp))
            // 随机短句：沿用旧开屏的选句与排版，只随新时间轴淡入
            Text(
                text = line,
                style = MaterialTheme.typography.bodyMedium,
                color = foreground,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .padding(horizontal = 32.dp)
                    .graphicsLayer {
                        alpha = greetingT
                        translationY = SplashTimeline.greetingRiseDp(elapsedMs).dp.toPx()
                    }
            )
        }
    }
}

/** 内容画完之后回调一次；用来告诉 Activity「开屏首帧已经上屏」。 */
private fun Modifier.reportFirstDraw(onDrawn: () -> Unit): Modifier = drawWithContent {
    drawContent()
    onDrawn()
}

/** H4：开屏时长与「移除动画」判定。 */
internal object SplashTiming {

    /** 首帧上报的兜底等待；超过这个时间就认定开屏已经上屏，强制放行系统开屏。 */
    const val FIRST_FRAME_FALLBACK_MS = 260L

    /**
     * 系统是否关掉了动画（缩放动画 = 0）。
     * 读失败一律按「没关」处理：宁可多显示一段，也不要把开屏卡住。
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
 * 开屏短句的取句逻辑（时段库 / 通用库 / 上次句子都经 [SplashLinePicker]）。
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

        // 低概率彩蛋句单独一组，4% 概率出现
        val rare = context.resources
            .getStringArray(R.array.splash_lines_rare)
            .filter { it.isNotBlank() }

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val lastLine = prefs.getString(KEY_LAST_LINE, null)
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val picked = SplashLinePicker.pick(
            hour = hour,
            general = general,
            byPeriod = byPeriod,
            lastLine = lastLine,
            rnd = Random(System.nanoTime()),
            rare = rare
        )
        if (picked.isBlank()) {
            // 数组缺失或为空时的兜底，任何时候都不该走到这里
            return context.getString(R.string.splash_line_default)
        }
        runCatching { prefs.edit().putString(KEY_LAST_LINE, picked).apply() }
        return picked
    }
}
