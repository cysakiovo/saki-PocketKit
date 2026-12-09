package com.saki.videocut.splash

import android.content.Context
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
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
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.saki.videocut.R
import java.util.Calendar
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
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
    val pocketT = SplashTimeline.pocketIn(elapsedMs)
    val writeT = SplashTimeline.writeT(elapsedMs)
    val wordmarkColor = colorResource(R.color.splash_wordmark)

    BoxWithConstraints(
        modifier = modifier
            .background(colorResource(R.color.splash_background))
            .graphicsLayer { alpha = pageAlpha }
    ) {
        val centerX = maxWidth / 2
        val centerY = maxHeight / 2
        // 袋子底边中点：袋身高 96dp，袋口线在 centerY - 20dp
        val pocketTop = centerY - 20.dp
        val pocketWidth = 160.dp
        val pocketHeight = 96.dp
        // 四件工具的扇形圆心 = 袋口正上方一点
        val forkX = centerX
        val forkY = centerY - 16.dp
        val radius = 118.dp
        val toolSize = 56.dp

        // 先画工具，再把袋子画上去：落袋那一段工具正好被袋子挡住，看起来就「装进去了」
        SplashTools.forEachIndexed { index, resId ->
            val inT = SplashTimeline.toolIn(elapsedMs, index)
            if (inT > 0f && SplashTimeline.toolVisible(elapsedMs, index)) {
                val angle = FAN_ANGLES[index]
                val fanX = forkX + radius * cos(angle)
                val fanY = forkY + radius * sin(angle)
                val drop = SplashTimeline.toolDrop(elapsedMs, index)
                val x = lerp(fanX, forkX, drop)
                val y = lerp(fanY, forkY, drop)
                Image(
                    painter = painterResource(resId),
                    // 装饰性图形，不参与无障碍朗读（短句才是开屏要念的内容）
                    contentDescription = null,
                    modifier = Modifier
                        .offset(x = x - toolSize / 2, y = y - toolSize / 2)
                        .size(toolSize)
                        .graphicsLayer {
                            alpha = inT * (1f - drop)
                            val s = inT * (1f - 0.32f * drop)
                            scaleX = s
                            scaleY = s
                        }
                )
            }
        }

        Image(
            painter = painterResource(R.drawable.ic_splash_pocket),
            contentDescription = null,
            modifier = Modifier
                .offset(
                    x = centerX - pocketWidth / 2,
                    y = pocketTop + SplashTimeline.pocketOffset(pocketT).dp
                )
                .size(pocketWidth, pocketHeight)
                .graphicsLayer { alpha = pocketT }
        )

        Canvas(
            modifier = Modifier
                .offset(x = centerX - 60.dp, y = pocketTop + 24.dp)
                .size(120.dp, 56.dp)
        ) {
            drawSakiWordmark(writeT, wordmarkColor)
        }

        // 短句：口袋位置的下方，从第 1 步开始常驻，跟整页一起淡出
        Text(
            text = line,
            style = MaterialTheme.typography.bodyMedium,
            // 底色是固定资源（必须与系统开屏一致），文字色也用同一套资源，深浅色都有对比度
            color = colorResource(R.color.splash_foreground),
            textAlign = TextAlign.Center,
            modifier = Modifier
                .offset(y = pocketTop + pocketHeight + 18.dp)
                .fillMaxWidth()
                .padding(horizontal = 32.dp)
                .graphicsLayer { alpha = SplashTimeline.greetingAlpha(elapsedMs) }
        )
    }
}

/** 四件工具，顺序 = 从左往右淡入的顺序（录像 / 文件 / 直播 / 图片，对应封面左下到右下）。 */
private val SplashTools = listOf(
    R.drawable.ic_splash_tool_cassette,
    R.drawable.ic_splash_tool_folder,
    R.drawable.ic_splash_tool_tv,
    R.drawable.ic_splash_tool_photo
)

/** 扇形角度（弧度）：-150° / -115° / -65° / -30°，落在袋口上方的半圆弧上。 */
private val FAN_ANGLES = listOf(
    Math.toRadians(-150.0).toFloat(),
    Math.toRadians(-115.0).toFloat(),
    Math.toRadians(-65.0).toFloat(),
    Math.toRadians(-30.0).toFloat()
)

private fun lerp(from: Dp, to: Dp, t: Float): Dp = from + (to - from) * t

/**
 * Saki 字标：按书写进度把每一笔从起点画到笔尖。
 *
 * 做法是 PathMeasure.getSegment(0, 总长 * 进度)，四笔按各自长度顺序推进，
 * 所以前面几笔写完才轮到后面，视觉上就是一笔一笔写出来。
 * 路径坐标与 drawable/ic_splash_wordmark_saki.xml 的 viewport（120 x 56）一致。
 */
private fun DrawScope.drawSakiWordmark(progress: Float, color: Color) {
    if (progress <= 0f) return
    val paths = WordmarkStrokes.paths
    val lengths = WordmarkStrokes.lengths
    val total = WordmarkStrokes.total
    val target = total * progress
    val scale = size.width / 120f
    val measure = PathMeasure()
    val segment = Path()
    var consumed = 0f
    // 路径绘制区是 13..92 x 8..47，在 120x56 的画布里手工居中
    withTransform({
        scale(scale, scale, pivot = Offset.Zero)
        translate(7.5f, 0.5f)
    }) {
        for (index in paths.indices) {
            val remain = target - consumed
            if (remain <= 0f) break
            val length = lengths[index]
            val take = min(length, remain)
            segment.reset()
            measure.setPath(paths[index], false)
            measure.getSegment(0f, take, segment, true)
            drawPath(
                path = segment,
                color = color,
                style = Stroke(
                    width = 5.5f,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round
                )
            )
            consumed += length
        }
    }
}

/** 字标的六条笔画与长度，只算一次。 */
private object WordmarkStrokes {
    val paths: List<Path> = buildList {
        // S
        add(Path().apply {
            moveTo(36f, 15f)
            cubicTo(28f, 8f, 15f, 12f, 16f, 20f)
            cubicTo(17f, 28f, 32f, 28f, 33f, 36f)
            cubicTo(34f, 45f, 21f, 47f, 13f, 40f)
        })
        // a：圆身 + 竖尾
        add(Path().apply {
            moveTo(56f, 27f)
            cubicTo(56f, 20f, 44f, 20f, 44f, 31f)
            cubicTo(44f, 42f, 56f, 41f, 56f, 32f)
            lineTo(56f, 22f)
        })
        add(Path().apply {
            moveTo(57f, 22f)
            lineTo(57f, 42f)
        })
        // k：竖 + 两个斜笔
        add(Path().apply {
            moveTo(67f, 12f)
            lineTo(67f, 42f)
        })
        add(Path().apply {
            moveTo(79f, 24f)
            lineTo(67f, 33f)
            lineTo(79f, 42f)
        })
        // i：竖 + 一点
        add(Path().apply {
            moveTo(89f, 27f)
            lineTo(89f, 42f)
        })
        add(Path().apply {
            moveTo(87.6f, 15.4f)
            lineTo(90.4f, 15.4f)
            lineTo(90.4f, 18.2f)
            lineTo(87.6f, 18.2f)
            close()
        })
    }

    val lengths: List<Float> = paths.map { path ->
        PathMeasure().apply { setPath(path, false) }.length
    }

    val total: Float = lengths.sum()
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
